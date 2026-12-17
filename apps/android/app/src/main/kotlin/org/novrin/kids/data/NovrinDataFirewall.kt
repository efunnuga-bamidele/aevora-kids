package org.novrin.kids.data

import android.Manifest
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.novrin.kids.policy.AndroidDevicePolicyGateway
import org.novrin.kids.policy.ExemptPackages
import org.novrin.kids.policy.PolicyManager
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import org.novrin.kids.sync.SyncLock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The mobile-data firewall (PLAN.md 7.9): a local VPN that only the blocked apps are routed into
 * ([VpnService.Builder.addAllowedApplication]). Their packets are never read: the kernel's tun queue fills and drops
 * them, so no thread wakes and no memory grows on our side. Nothing leaves the phone; unblocked apps are not routed.
 *
 * With nothing to block (Wi-Fi, no network, or every app allowed) the VPN is torn down and the always-on setting cleared:
 * an always-on VPN that is not connected shows the system's "disconnected from always-on VPN" notification, and a VPN
 * with no allowed apps would capture every app. Consent is not lost: as Device Owner, setting the always-on package
 * again grants it with no prompt, and DISALLOW_CONFIG_VPN keeps every other VPN out meanwhile.
 *
 * No foreground service: the system starts it (always-on, with a temporary allowlist) and binds it once established.
 */
class NovrinDataFirewall : VpnService(), FirewallTunnel {
    // Touched from the main thread (revoke, destroy) and the firewall thread (apply): only under this instance's lock.
    private var tun: ParcelFileDescriptor? = null
    private var routed: Set<String> = emptySet()

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        DataFirewall.evaluateAsync(applicationContext)
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        close()
        // The child cannot revoke it (DISALLOW_CONFIG_VPN); something else did. Put it back if still needed.
        DataFirewall.evaluateAsync(applicationContext)
    }

    override fun onDestroy() {
        close()
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** Routes exactly [blocked] into the VPN; an empty set tears it down and stops the service. Safe from any thread. */
    @Synchronized
    override fun apply(blocked: Set<String>): Set<String> {
        if (blocked.isEmpty()) {
            close()
            stopSelf()
            return emptySet()
        }
        if (blocked == routed && tun != null) return routed
        val builder = Builder()
            .setSession("Novrin data limits")
            .addAddress("10.111.222.1", 32)
            .addRoute("0.0.0.0", 0)
            .addAddress("fd6e:6f76:7269:6e00::1", 128)
            .addRoute("::", 0)
            // DNS into the tun too, so a blocked app's lookups are dropped like the rest.
            .addDnsServer("10.111.222.2")
            .setBlocking(false)
        val added = blocked.filter {
            try { builder.addAllowedApplication(it); true } catch (e: PackageManager.NameNotFoundException) { false }
        }.toSet()
        if (added.isEmpty()) return apply(emptySet()) // no allowed app would mean every app
        val next = builder.establish() ?: run { Log.w(TAG, "establish refused: no VPN consent"); return emptySet() }
        tun?.close()
        tun = next
        routed = added
        return added
    }

    @Synchronized
    private fun close() {
        try { tun?.close() } catch (e: java.io.IOException) { /* already gone */ }
        tun = null
        routed = emptySet()
    }

    companion object {
        private const val TAG = "NovrinData"

        @Volatile var instance: NovrinDataFirewall? = null
    }
}

/** Gathers the phone's state, decides with [DataFirewallPlan] and drives [NovrinDataFirewall]. */
object DataFirewall {
    private const val TAG = "NovrinData"
    private const val MIN_GAP_MS = 5_000L
    private val thread = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var callbackRegistered = false
    @Volatile private var appContext: Context? = null
    private val scheduler = EvaluationScheduler(
        MIN_GAP_MS,
        System::currentTimeMillis,
        { delay, task -> thread.schedule(task, delay, TimeUnit.MILLISECONDS) },
    ) {
        val app = appContext ?: return@EvaluationScheduler
        try { evaluate(app) } catch (e: RuntimeException) { Log.w(TAG, "data firewall evaluation failed", e) }
    }

    /** Evaluates on the firewall thread, coalesced: at most one pending, 5 s apart ([EvaluationScheduler]). */
    fun evaluateAsync(context: Context) {
        appContext = context.applicationContext
        scheduler.request()
    }

    /**
     * Closes a running tunnel and stops the service now, from any thread. For the release: clearing always-on alone
     * does not stop a VPN that is already established.
     */
    fun release() {
        FirewallDriver.release { NovrinDataFirewall.instance }
    }

    private fun evaluate(context: Context) {
        val settings = Settings(KeystoreStore(context))
        val gateway = AndroidDevicePolicyGateway(context)
        val policy = PolicyManager(gateway, settings)
        if (!policy.isDeviceOwner || settings.released) {
            release()
            return
        }
        registerNetworkCallback(context)
        val now = System.currentTimeMillis()
        val exempt = DataCandidates.exempt(ExemptPackages.build(gateway))
        val network = networkKind(context)
        val candidates = DataCandidates.candidates(installed(context), exempt)
        val usage = if (network == NetworkKind.MOBILE) usageSnapshot(context, exempt, now) else null
        val decisions = DataDecisions(settings)
        val blocked = DataFirewallPlan(decisions).blocked(network, candidates, usage, now)
        FirewallDriver.drive(blocked, NovrinDataFirewall.instance, gateway, policy)
        Log.i(TAG, "network $network: ${blocked.size} of ${candidates.size} apps blocked")
        // Usage only grows on mobile data, so the warnings are checked with the usage already read for the firewall.
        if (usage != null) {
            val due = decisions.warnings(usage.today.byApp, usage.weekBytes, usage.monthBytes, now)
            // Not posted (notifications are off): not given, so it shows later the same period.
            if (!DataWarningNotification.show(context, due)) decisions.unmarkWarnings(due, now)
        }
    }

    private fun registerNetworkCallback(context: Context) {
        if (callbackRegistered) return
        callbackRegistered = true
        context.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            // Also fires on signal-strength changes: only a change of network kind re-evaluates.
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = scheduler.onNetwork(kindOf(caps))

            override fun onLost(network: Network) = scheduler.onNetwork(NetworkKind.NONE)
        })
    }

    private fun networkKind(context: Context): NetworkKind {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.activeNetwork?.let(cm::getNetworkCapabilities) ?: return NetworkKind.NONE
        return kindOf(caps)
    }

    private fun kindOf(caps: NetworkCapabilities) = NetworkKind.of(
        cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
        wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
    )

    private fun installed(context: Context): List<InstalledApp> {
        @Suppress("DEPRECATION") // the flags overload needs API 33; minSdk is 29
        val pkgs = context.packageManager.getInstalledPackages(PackageManager.GET_PERMISSIONS)
        return pkgs.mapNotNull { p ->
            val uid = p.applicationInfo?.uid ?: return@mapNotNull null
            InstalledApp(p.packageName, uid, p.requestedPermissions?.contains(Manifest.permission.INTERNET) == true)
        }
    }

    /** Mobile bytes per uid from [start] to [end]. Device Owner has device-wide access (NetworkStatsAccess). */
    private fun bytesByUid(context: Context, start: Long, end: Long): Map<Int, Long> {
        val out = mutableMapOf<Int, Long>()
        @Suppress("DEPRECATION") // TYPE_MOBILE is still the querySummary network type; null subscriber = every SIM
        val stats = context.getSystemService(NetworkStatsManager::class.java)
            .querySummary(ConnectivityManager.TYPE_MOBILE, null, start, end)
        stats.use {
            val b = android.app.usage.NetworkStats.Bucket()
            while (it.getNextBucket(b)) out[b.uid] = (out[b.uid] ?: 0L) + b.rxBytes + b.txBytes
        }
        return out
    }

    private fun usage(context: Context, exempt: Set<String>, start: Long, end: Long): Usage {
        val pm = context.packageManager
        return DataUsage.byPackage(bytesByUid(context, start, end), { pm.getPackagesForUid(it)?.toList() }, exempt)
    }

    /** Mobile MB (10^6 bytes) used today (Africa/Lagos), every app counted; null when the phone will not say. For STATUS. */
    fun mobileMbToday(context: Context): Long? = try {
        val now = System.currentTimeMillis()
        bytesByUid(context, DataUsage.startOfDay(now), now).values.sum() / 1_000_000L
    } catch (e: RuntimeException) {
        null
    }

    /** Null when the usage query is refused: [DataFirewallPlan.blocked] then fails closed on limits. */
    private fun usageSnapshot(context: Context, exempt: Set<String>, now: Long): UsageSnapshot? = try {
        UsageSnapshot(
            today = usage(context, exempt, DataUsage.startOfDay(now), now),
            weekBytes = usage(context, exempt, DataUsage.startOfWeek(now), now).total,
            monthBytes = usage(context, exempt, DataUsage.startOfMonth(now), now).total,
        )
    } catch (e: SecurityException) {
        Log.w(TAG, "mobile usage unavailable; limits fail closed", e)
        null
    }

    /**
     * Queues today's per-app mobile usage at most every 15 minutes, and yesterday's final totals once after midnight.
     * Called by the sync worker before its cycle, so they go up in that cycle.
     */
    fun enqueueUsage(context: Context, settings: Settings) {
        val childId = settings.childId ?: return
        val deviceId = settings.deviceId ?: return
        val store = KeystoreStore(context)
        val now = System.currentTimeMillis()
        if (!DataUsageUpload.due(store.get(UPLOADED_AT)?.toLongOrNull() ?: 0L, now)) return
        val exempt = try {
            DataCandidates.exempt(ExemptPackages.build(AndroidDevicePolicyGateway(context)))
        } catch (e: RuntimeException) { DataCandidates.exempt(emptySet()) }
        try {
            val rows = mutableListOf<kotlinx.serialization.json.JsonObject>()
            val yesterday = DataUsageUpload.yesterday(now)
            if (store.get(FINAL_DAY) != yesterday.toString()) {
                val start = DataUsage.startOfDay(now) - 1 // a moment of yesterday
                rows += DataUsageUpload.rows(childId, deviceId, yesterday, usage(context, exempt, DataUsage.startOfDay(start), DataUsage.startOfDay(now)))
            }
            rows += DataUsageUpload.rows(childId, deviceId, DataDecisions.lagosDate(now), usage(context, exempt, DataUsage.startOfDay(now), now))
            synchronized(SyncLock) { DataUsageUpload.enqueue(settings, rows) }
            store.put(FINAL_DAY, yesterday.toString())
            store.put(UPLOADED_AT, now.toString())
        } catch (e: SecurityException) {
            Log.w(TAG, "mobile usage unavailable; nothing uploaded", e)
        }
    }

    private const val UPLOADED_AT = "data_usage_uploaded_at"
    private const val FINAL_DAY = "data_usage_final_day"
}

/** Re-evaluates the firewall every 5 minutes: a self-renewing one-off job (periodic work cannot go below 15). */
class DataFirewallWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        DataFirewall.evaluateAsync(applicationContext)
        val released = try { Settings(KeystoreStore(applicationContext)).released } catch (e: RuntimeException) { false }
        if (!released) schedule(applicationContext, renew = true)
        return Result.success()
    }

    companion object {
        private const val NAME = "novrin-data-firewall"

        fun schedule(context: Context, renew: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<DataFirewallWorker>().setInitialDelay(5, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME, if (renew) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, request,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
