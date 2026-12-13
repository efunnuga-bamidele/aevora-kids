package org.novrin.kids.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.novrin.kids.store.Settings
import org.novrin.kids.sync.UploadQueue
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** One installed package as the phone reports it. */
data class InstalledApp(val packageName: String, val uid: Int, val usesInternet: Boolean)

/** The default network the phone uses right now. Only [MOBILE] is limited (SHARED_RULES.md 3.1). */
enum class NetworkKind { MOBILE, OTHER, NONE }

/** Which packages the data firewall may block, and which are never blocked nor counted. Pure, for JVM tests. */
object DataCandidates {
    /** android.os.Process.FIRST_APPLICATION_UID: below it are the core system UIDs (root, system, phone, DNS...). */
    const val FIRST_APPLICATION_UID = 10_000

    /**
     * Phone, IMS, SMS/MMS, downloads, captive portal, network stack, Play services and the Play Store: calls, SMS, MMS,
     * push and updates keep working. Most run under a system UID anyway; the names cover the ones that do not.
     */
    val SYSTEM_ESSENTIALS: Set<String> = setOf(
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.providers.telephony",
        "com.android.mms.service",
        "com.android.mms",
        "com.android.ims",
        "com.android.ims.rcsservice",
        "com.google.android.ims",
        "com.android.stk",
        "com.android.cellbroadcastreceiver",
        "com.google.android.cellbroadcastreceiver",
        "com.android.providers.downloads",
        "com.android.captiveportallogin",
        "com.google.android.captiveportallogin",
        "com.android.networkstack",
        "com.google.android.networkstack",
        "com.android.networkstack.tethering",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.vending",
    )

    /** Never blocked and never counted: this app, [lockExempt] (ExemptPackages: dialer, SMS, clock, contacts) and [SYSTEM_ESSENTIALS]. */
    fun exempt(lockExempt: Set<String>): Set<String> = lockExempt + SYSTEM_ESSENTIALS + DataDecisions.OWN_PACKAGE

    /** Installed app packages holding INTERNET, minus [exempt] and the core system UIDs. */
    fun candidates(installed: Collection<InstalledApp>, exempt: Set<String>): Set<String> =
        installed.filter { it.usesInternet && it.uid >= FIRST_APPLICATION_UID && it.packageName !in exempt }
            .map { it.packageName }.toSet()
}

/** Mobile usage of one period, per counted package, plus the total of the counted ones. */
data class Usage(val byApp: Map<String, Long>) {
    val total: Long get() = byApp.values.sum()
}

/** Aggregates NetworkStats summaries (bytes per uid) and the Lagos periods they cover. Pure, for JVM tests. */
object DataUsage {
    /**
     * Bytes per package from [bytesByUid]. A uid is attributed to the first package [packagesForUid] gives (shared
     * uids: every package of that uid counts as that one). Core system uids, unknown uids and [exempt] packages are left
     * out, so nothing always-allowed is counted.
     */
    fun byPackage(bytesByUid: Map<Int, Long>, packagesForUid: (Int) -> List<String>?, exempt: Set<String>): Usage {
        val out = mutableMapOf<String, Long>()
        for ((uid, bytes) in bytesByUid) {
            if (uid < DataCandidates.FIRST_APPLICATION_UID || bytes <= 0) continue
            val pkg = packagesForUid(uid)?.firstOrNull() ?: continue
            if (pkg in exempt) continue
            out[pkg] = (out[pkg] ?: 0L) + bytes
        }
        return Usage(out)
    }

    fun startOfDay(nowMillis: Long): Long = DataDecisions.lagosDate(nowMillis).millis()

    /** Monday 00:00 Lagos of the week holding [nowMillis] (SHARED_RULES.md 3.3: weeks run Monday to Sunday). */
    fun startOfWeek(nowMillis: Long): Long =
        DataDecisions.lagosDate(nowMillis).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).millis()

    fun startOfMonth(nowMillis: Long): Long = DataDecisions.lagosDate(nowMillis).withDayOfMonth(1).millis()

    private fun LocalDate.millis() = atStartOfDay(DataDecisions.LAGOS).toInstant().toEpochMilli()
}

/** Today's, this week's and this month's counted mobile usage. */
data class UsageSnapshot(val today: Usage, val weekBytes: Long, val monthBytes: Long)

/** Decides which packages the firewall routes into the VPN and drops. Pure, for JVM tests. */
class DataFirewallPlan(private val decisions: DataDecisions) {
    /**
     * The packages to block now. Nothing unless the default network is [NetworkKind.MOBILE]: Wi-Fi is not limited.
     * With [usage] unknown (the usage query was refused) limits cannot be checked, so they fail closed: an app is
     * blocked if it would be blocked at zero usage, or if any limit applies to it at all.
     */
    fun blocked(network: NetworkKind, candidates: Set<String>, usage: UsageSnapshot?, nowMillis: Long): Set<String> {
        if (network != NetworkKind.MOBILE) return emptySet()
        val u = usage ?: UsageSnapshot(Usage(emptyMap()), 0L, 0L)
        val blocked = decisions.blockedApps(candidates, u.today.byApp, u.weekBytes, u.monthBytes, nowMillis).keys
        if (usage != null) return blocked
        return blocked + (candidates - blocked).filter {
            decisions.decide(it, emptyMap(), 0L, 0L, nowMillis).remainingMb != null
        }
    }

}

/** The data_usage upload (DEVICE_SYNC.md 3.4): one upsert row per app with bytes > 0, bytes = the day's total so far. */
object DataUsageUpload {
    const val PATH = "/rest/v1/data_usage?on_conflict=device_id,day,app,network"

    fun rows(childId: String, deviceId: String, day: LocalDate, usage: Usage): List<JsonObject> =
        usage.byApp.filterValues { it > 0 }.toSortedMap().map { (app, bytes) ->
            buildJsonObject {
                put("child_id", childId); put("device_id", deviceId); put("day", day.toString())
                put("app", app); put("network", "mobile"); put("bytes", bytes)
            }
        }

    /**
     * Queues [rows] as upserts. A queued row for the same day and app is dropped first: its total is superseded, so the
     * queue never grows while offline.
     */
    fun enqueue(settings: Settings, rows: List<JsonObject>) {
        if (rows.isEmpty()) return
        val keys = rows.map { key(it) }.toSet()
        val kept = settings.uploadQueueJson?.let { Json.parseToJsonElement(it).jsonArray.map { e -> e.jsonObject } }.orEmpty()
            .filterNot { item ->
                (item["path"] as? JsonPrimitive)?.content == PATH && (item["body"] as? JsonObject)?.let(::key) in keys
            }
        settings.uploadQueueJson = JsonArray(kept).toString()
        val queue = UploadQueue(settings)
        for (r in rows) queue.enqueue(PATH, r, upsert = true)
    }

    private fun key(o: JsonObject) = "${(o["day"] as? JsonPrimitive)?.content}|${(o["app"] as? JsonPrimitive)?.content}"

    /** At most every 15 minutes (the mobile-data sync rate). */
    const val INTERVAL_MS = 15 * 60_000L

    fun due(lastAt: Long, now: Long): Boolean = lastAt <= 0L || now < lastAt || now - lastAt >= INTERVAL_MS

    /** Yesterday (Lagos) at [nowMillis], whose final totals go up once after midnight. */
    fun yesterday(nowMillis: Long): LocalDate = DataDecisions.lagosDate(nowMillis).minusDays(1)
}
