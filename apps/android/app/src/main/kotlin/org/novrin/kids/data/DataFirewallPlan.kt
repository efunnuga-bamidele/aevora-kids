package org.novrin.kids.data

import android.os.UserManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.novrin.kids.policy.DevicePolicyGateway
import org.novrin.kids.policy.PolicyManager
import org.novrin.kids.store.Settings
import org.novrin.kids.sync.UploadQueue
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** One installed package as the phone reports it. */
data class InstalledApp(val packageName: String, val uid: Int, val usesInternet: Boolean)

/** The default network the phone uses right now. Only [MOBILE] is limited (SHARED_RULES.md 3.1). */
enum class NetworkKind {
    MOBILE, OTHER, NONE;

    companion object {
        /** A default network with these transports: cellular without Wi-Fi is [MOBILE], anything else [OTHER]. */
        fun of(cellular: Boolean, wifi: Boolean): NetworkKind = if (cellular && !wifi) MOBILE else OTHER
    }
}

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

    /**
     * Installed app packages holding INTERNET, minus [exempt] and the core system UIDs. The VPN routes a whole UID
     * ([android.net.VpnService.Builder.addAllowedApplication]), so a package sharing a UID with an exempt one is left
     * out too: blocking it would block the exempt package.
     */
    fun candidates(installed: Collection<InstalledApp>, exempt: Set<String>): Set<String> {
        val exemptUids = installed.filter { it.packageName in exempt }.map { it.uid }.toSet()
        return installed.filter {
            it.usesInternet && it.uid >= FIRST_APPLICATION_UID && it.packageName !in exempt && it.uid !in exemptUids
        }.map { it.packageName }.toSet()
    }
}

/** Mobile usage of one period, per counted package, plus the total of the counted ones. */
data class Usage(val byApp: Map<String, Long>) {
    val total: Long get() = byApp.values.sum()
}

/** Aggregates NetworkStats summaries (bytes per uid) and the Lagos periods they cover. Pure, for JVM tests. */
object DataUsage {
    /**
     * Bytes per package from [bytesByUid]. A uid is attributed to the first package [packagesForUid] gives (shared
     * uids: every package of that uid counts as that one). Core system uids, unknown uids and uids holding any [exempt]
     * package are left out, so nothing always-allowed is counted.
     */
    fun byPackage(bytesByUid: Map<Int, Long>, packagesForUid: (Int) -> List<String>?, exempt: Set<String>): Usage {
        val out = mutableMapOf<String, Long>()
        for ((uid, bytes) in bytesByUid) {
            if (uid < DataCandidates.FIRST_APPLICATION_UID || bytes <= 0) continue
            val pkgs = packagesForUid(uid) ?: continue
            if (pkgs.any { it in exempt }) continue
            val pkg = pkgs.firstOrNull() ?: continue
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

/** The VPN service as [FirewallDriver] sees it: routes exactly the given packages, an empty set tears it down. */
interface FirewallTunnel {
    fun apply(blocked: Set<String>): Set<String>
}

/** Drives the running [FirewallTunnel] and the always-on VPN setting for a decided blocked set. */
object FirewallDriver {
    /**
     * With something to block, routes it into [tunnel], or starts the firewall when no service runs (it evaluates again
     * once started). With nothing to block, tears the tunnel down and clears always-on, so no stale always-on VPN is
     * left disconnected; DISALLOW_CONFIG_VPN keeps every other VPN out meanwhile.
     */
    fun drive(blocked: Set<String>, tunnel: FirewallTunnel?, gateway: DevicePolicyGateway, policy: PolicyManager): Unit = synchronized(lock) {
        // Checked again under the lock [release] takes: a release that landed while this evaluation ran is never undone.
        if (!policy.dataFirewallAllowed) {
            tunnel?.apply(emptySet())
            return
        }
        when {
            blocked.isNotEmpty() && tunnel != null -> tunnel.apply(blocked)
            blocked.isNotEmpty() -> policy.startDataFirewall()
            else -> {
                tunnel?.apply(emptySet())
                gateway.addUserRestriction(UserManager.DISALLOW_CONFIG_VPN)
                gateway.setAlwaysOnVpn(false)
            }
        }
    }

    /** Closes the running tunnel ([tunnel] is read under the lock), never while [drive] is routing apps into it. */
    fun release(tunnel: () -> FirewallTunnel?): Unit = synchronized(lock) {
        tunnel()?.apply(emptySet())
    }

    private val lock = Any()
}

/**
 * Turns evaluation requests into firewall evaluations: at most one pending, each starting at least [minGapMs] after the
 * previous one began. Network callbacks only count when the kind of network changes ([onNetwork]): capability changes
 * also fire on every signal-strength change, and each evaluation lists packages and queries usage. Thread-safe.
 */
class EvaluationScheduler(
    private val minGapMs: Long,
    private val clock: () -> Long,
    private val schedule: (delayMs: Long, task: () -> Unit) -> Unit,
    private val evaluate: () -> Unit,
) {
    private var lastKind: NetworkKind? = null
    private var pending = false
    private var lastStart: Long? = null

    /** A default-network callback: evaluates only if the kind of network differs from the last one seen. */
    @Synchronized
    fun onNetwork(kind: NetworkKind) {
        if (kind == lastKind) return
        lastKind = kind
        request()
    }

    /** Evaluates soon; joins the pending evaluation if there is one. */
    @Synchronized
    fun request() {
        if (pending) return
        pending = true
        val delay = lastStart?.let { (it + minGapMs - clock()).coerceIn(0L, minGapMs) } ?: 0L
        schedule(delay, ::run)
    }

    private fun run() {
        synchronized(this) {
            pending = false
            lastStart = clock()
        }
        evaluate()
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
