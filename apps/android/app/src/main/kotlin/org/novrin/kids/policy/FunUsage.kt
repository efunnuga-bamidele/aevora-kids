package org.novrin.kids.policy

import org.novrin.kids.rules.AppCategory

/**
 * One UsageStatsManager event that moves an app to or from the front: [Kind.RESUMED] / [Kind.PAUSED] / [Kind.STOPPED]
 * for [pkg], or a device-wide one (screen, keyguard, shutdown, startup) whose [pkg] is not used.
 */
data class ForegroundEvent(val pkg: String, val timeMillis: Long, val kind: Kind) {
    constructor(pkg: String, timeMillis: Long, resumed: Boolean) : this(pkg, timeMillis, if (resumed) Kind.RESUMED else Kind.PAUSED)

    enum class Kind { RESUMED, PAUSED, STOPPED, SCREEN_INTERACTIVE, SCREEN_NON_INTERACTIVE, KEYGUARD_SHOWN, DEVICE_SHUTDOWN, DEVICE_STARTUP }
}

/** The phone's foreground events between two instants, oldest first; null when the phone will not say (no usage access). */
fun interface UsageSource {
    fun events(fromMillis: Long, toMillis: Long): List<ForegroundEvent>?
}

/** SHARED_RULES.md 4.1 "today's fun minutes used", measured on the phone. */
object FunUsage {
    private val CLOSE_ALL = setOf(
        ForegroundEvent.Kind.SCREEN_NON_INTERACTIVE, ForegroundEvent.Kind.KEYGUARD_SHOWN, ForegroundEvent.Kind.DEVICE_SHUTDOWN,
    )

    /**
     * Whole minutes (rounded down) in [fromMillis] (Lagos midnight) to [nowMillis] during which a fun app was in front.
     * Fun is category `fun` or no category; apps [alwaysAllowed] says are always allowed are never counted. A span ends
     * at the app's pause or stop, or for every app at screen off, keyguard shown or shutdown; after a startup with no
     * shutdown (the battery died) at the last event before it. A span still open counts up to [nowMillis] only for the
     * app last resumed while the screen is on; any other (it crashed) ends when another app came to the front. A pause
     * with no resume seen since [fromMillis] (opened before midnight) counts from [fromMillis]. Overlapping time (split
     * screen) is counted once.
     */
    fun minutesUsed(
        events: List<ForegroundEvent>,
        fromMillis: Long,
        nowMillis: Long,
        categories: Map<String, AppCategory>,
        alwaysAllowed: (String) -> Boolean,
    ): Int {
        fun isFun(pkg: String) = !alwaysAllowed(pkg) && (categories[pkg] ?: AppCategory.FUN) == AppCategory.FUN
        val sorted = events.sortedBy { it.timeMillis }
        val spans = mutableListOf<LongRange>()
        val openSince = mutableMapOf<String, Long>()
        val seen = mutableSetOf<String>()
        var foreground: String? = null
        var interactive = true
        var lastSeen = fromMillis
        var firstCloseAt: Long? = null
        fun closeAll(at: Long) {
            openSince.values.forEach { spans += it..at }
            openSince.clear()
            if (firstCloseAt == null) firstCloseAt = at
        }
        for (e in sorted) {
            when (e.kind) {
                ForegroundEvent.Kind.RESUMED -> {
                    foreground = e.pkg
                    if (isFun(e.pkg)) openSince.putIfAbsent(e.pkg, e.timeMillis)
                }
                ForegroundEvent.Kind.PAUSED -> {
                    val open = openSince.remove(e.pkg)
                    when {
                        open != null -> spans += open..e.timeMillis
                        // In front since before midnight: until then, or the first screen off or shutdown before.
                        e.pkg !in seen && isFun(e.pkg) -> spans += fromMillis..minOf(e.timeMillis, firstCloseAt ?: e.timeMillis)
                    }
                }
                ForegroundEvent.Kind.SCREEN_INTERACTIVE -> interactive = true
                ForegroundEvent.Kind.SCREEN_NON_INTERACTIVE -> interactive = false
                ForegroundEvent.Kind.DEVICE_STARTUP -> {
                    foreground = null
                    interactive = true
                }
                else -> Unit
            }
            // A stop ends that app's span; screen off, keyguard and shutdown end every one. A startup with no shutdown
            // seen (the battery died) ends them at the last event before it, the last sign the phone was on.
            if (e.kind == ForegroundEvent.Kind.STOPPED) openSince.remove(e.pkg)?.let { spans += it..e.timeMillis }
            if (e.kind in CLOSE_ALL) closeAll(e.timeMillis)
            if (e.kind == ForegroundEvent.Kind.DEVICE_STARTUP) closeAll(lastSeen)
            if (e.kind <= ForegroundEvent.Kind.STOPPED) seen += e.pkg
            lastSeen = e.timeMillis
        }
        for ((pkg, start) in openSince) {
            val end = if (pkg == foreground && interactive) nowMillis
            else sorted.firstOrNull { it.kind == ForegroundEvent.Kind.RESUMED && it.pkg != pkg && it.timeMillis >= start }?.timeMillis
            if (end != null) spans += start..end
        }
        var total = 0L
        var end = fromMillis
        for (s in spans.map { maxOf(it.first, fromMillis)..minOf(it.last, nowMillis) }.sortedBy { it.first }) {
            val start = maxOf(s.first, end)
            if (s.last > start) {
                total += s.last - start
                end = s.last
            }
        }
        return (total / 60_000L).toInt()
    }
}
