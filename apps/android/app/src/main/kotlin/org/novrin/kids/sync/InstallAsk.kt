package org.novrin.kids.sync

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.novrin.kids.rules.Commands
import org.novrin.kids.store.EnrolmentState
import org.novrin.kids.store.Settings
import kotlin.math.abs

/** What the status screen shows after the child taps "Ask". */
data class AskResult(val message: String, val ok: Boolean)

/**
 * "Ask to install an app": the child names an app (and, if they know it, its package name) and the phone queues an
 * `install_app` request for the parents (DEVICE_SYNC.md 3.4). The name and package follow the same rules as the
 * `approve_install` command an approval sends back ([Commands.isAppName], [Commands.isPackageName]), so every ask a
 * parent approves can reach the phone. At most [MAX_PER_HOUR] asks an hour, so a child cannot flood the parents.
 */
object InstallAsk {
    const val PATH = "/rest/v1/request"
    const val MAX_PER_HOUR = 5
    const val WINDOW_MS = 60 * 60_000L

    sealed interface Built {
        data class Ok(val body: JsonObject) : Built
        data class Refused(val message: String) : Built
    }

    /**
     * The request row for [childId]. The name is trimmed and must pass [Commands.isAppName]. A blank package is left
     * out; any other package must pass [Commands.isPackageName], or the ask is refused (never silently dropped, so the
     * child can fix it or clear it).
     */
    fun build(childId: String, appName: String, pkg: String): Built {
        val name = appName.trim()
        val p = pkg.trim()
        return when {
            name.isEmpty() -> Built.Refused("Type the app's name.")
            name.length > 100 -> Built.Refused("That name is too long.")
            !Commands.isAppName(name) -> Built.Refused("Type the name again using letters and numbers.")
            p.isNotEmpty() && !Commands.isPackageName(p) -> Built.Refused("That package name looks wrong. Leave it empty if you are not sure.")
            else -> Built.Ok(buildJsonObject {
                put("child_id", childId)
                put("kind", "install_app")
                putJsonObject("detail") {
                    put("app_name", name)
                    if (p.isNotEmpty()) put("package", p)
                }
            })
        }
    }

    /** The ask times that still count at [now]: within the last hour. Times over an hour ahead (a clock set back) are dropped. */
    fun recent(times: List<Long>, now: Long): List<Long> = times.filter { abs(now - it) < WINDOW_MS }

    fun allowed(times: List<Long>, now: Long): Boolean = recent(times, now).size < MAX_PER_HOUR

    /** Checks, queues and counts one ask. Under [SyncLock]: the sync reads and rewrites the same upload queue. */
    fun ask(settings: Settings, appName: String, pkg: String, now: Long): AskResult = synchronized(SyncLock) {
        val childId = settings.childId
        if (settings.enrolmentState != EnrolmentState.ENROLLED || childId == null) {
            return AskResult(NOT_LINKED, ok = false)
        }
        val times = recent(settings.installAskTimes, now)
        if (times.size >= MAX_PER_HOUR) return AskResult("You have asked $MAX_PER_HOUR times this hour. Wait a bit, then ask again.", ok = false)
        when (val built = build(childId, appName, pkg)) {
            is Built.Refused -> AskResult(built.message, ok = false)
            is Built.Ok -> {
                UploadQueue(settings).enqueue(PATH, built.body)
                settings.installAskTimes = times + now
                AskResult("Asked. A parent will decide.", ok = true)
            }
        }
    }

    /** The notification the child sees when a parent's approval opens the install window. */
    fun approvedText(appName: String, minutes: Int): String =
        "Approved: you can install $appName now, for $minutes ${if (minutes == 1) "minute" else "minutes"}."

    const val NOT_LINKED = "Asking for apps works once a grown-up links this phone to Novrin Parent."
}
