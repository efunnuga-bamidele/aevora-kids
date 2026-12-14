package org.novrin.kids.policy

import org.novrin.kids.rules.AppCategory

/** One app coming to the front ([resumed]) or leaving it, as UsageStatsManager reports (ACTIVITY_RESUMED / ACTIVITY_PAUSED). */
data class ForegroundEvent(val pkg: String, val timeMillis: Long, val resumed: Boolean)

/** The phone's foreground events between two instants, oldest first; null when the phone will not say (no usage access). */
fun interface UsageSource {
    fun events(fromMillis: Long, toMillis: Long): List<ForegroundEvent>?
}

/** SHARED_RULES.md 4.1 "today's fun minutes used", measured on the phone. */
object FunUsage {
    /**
     * Whole minutes (rounded down) in [fromMillis] (Lagos midnight) to [nowMillis] during which a fun app was in front.
     * Fun is category `fun` or no category; apps [alwaysAllowed] says are always allowed are never counted. An app still in
     * front counts up to [nowMillis]; a pause with no resume seen since [fromMillis] (opened before midnight) counts from
     * [fromMillis]. Overlapping time (split screen) is counted once.
     */
    fun minutesUsed(
        events: List<ForegroundEvent>,
        fromMillis: Long,
        nowMillis: Long,
        categories: Map<String, AppCategory>,
        alwaysAllowed: (String) -> Boolean,
    ): Int {
        val spans = mutableListOf<LongRange>()
        val openSince = mutableMapOf<String, Long>()
        val seen = mutableSetOf<String>()
        for (e in events.sortedBy { it.timeMillis }) {
            if (alwaysAllowed(e.pkg)) continue
            if ((categories[e.pkg] ?: AppCategory.FUN) != AppCategory.FUN) continue
            if (e.resumed) {
                openSince.putIfAbsent(e.pkg, e.timeMillis)
            } else {
                val start = openSince.remove(e.pkg) ?: if (e.pkg in seen) null else fromMillis
                if (start != null) spans += start..e.timeMillis
            }
            seen += e.pkg
        }
        openSince.values.forEach { spans += it..nowMillis }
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
