package org.novrin.kids.sync

import android.content.Context
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.Build
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.novrin.kids.BuildConfig
import org.novrin.kids.data.DataFirewall
import org.novrin.kids.data.DataFirewallWorker
import org.novrin.kids.policy.AndroidDevicePolicyGateway
import org.novrin.kids.policy.AndroidDnsProbe
import org.novrin.kids.policy.PhoneSchedule
import org.novrin.kids.policy.SafeBrowsingWatch
import org.novrin.kids.policy.SetupModeWorker
import org.novrin.kids.sms.AndroidSmsSender
import org.novrin.kids.sms.ParentSms
import org.novrin.kids.sms.TamperAlerts
import org.novrin.kids.sms.TamperKind
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import org.novrin.kids.update.UpdateWorker
import org.novrin.kids.update.Updater
import org.novrin.kids.update.deviceInstallRestriction
import java.util.concurrent.TimeUnit

/**
 * Redeems a pending setup code, then runs one [SyncEngine] cycle.
 *
 * Network policy (DEVICE_SYNC.md section 3), all through WorkManager, no foreground service:
 * - a unique periodic job every 15 minutes (WorkManager's minimum), the mobile-data rate. It has no network
 *   constraint: a network-constrained job waits for a validated network, and a phone whose safe-browsing Private DNS
 *   is unreachable never validates one, so it must still run to notice ([SafeBrowsingWatch]). With no network it ends
 *   OFFLINE at once;
 * - on Wi-Fi a self-renewing one-off job 60 s after each run, constrained to an unmetered network. Off Wi-Fi it
 *   simply waits; it resumes when Wi-Fi returns. Doze can stretch the 60 s while the screen is off.
 * - on mobile data the rules are fetched only when due (SyncEngine.rulesDue), to save data;
 * - every run takes [SyncLock] (inside SyncEngine and Enroller), so overlapping jobs run one after another;
 * - "now" runs after enrolment, boot and setup are plain one-off jobs, not expedited: expedited work on
 *   Android 10 and 11 needs a foreground-service notification.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val settings = Settings(KeystoreStore(applicationContext))
        try {
            cycle(settings)
        } finally {
            // Every run, a retry included: the protections are re-applied, so a setup mode that ended while its job was
            // lost still ends, and the Wi-Fi loop goes on.
            try {
                SetupModeWorker.reapply(applicationContext)
            } catch (e: RuntimeException) {
                Log.w(TAG, "re-applying the protections failed", e)
            }
            // Released: the jobs were cancelled and must stay so.
            val released = try { settings.released } catch (e: RuntimeException) { false }
            if (!released && (inputData.getBoolean(KEY_FAST, false) || isUnmetered())) scheduleFast(applicationContext, renew = inputData.getBoolean(KEY_FAST, false))
        }
    }

    /** One run without the per-run re-apply and rescheduling ([doWork]); retry while a setup code cannot be redeemed yet. */
    private fun cycle(settings: Settings): Result {
        val backend = backend(settings)
        try {
            // A self-update killed between lifting the install restriction and committing never puts it back itself.
            if (Updater.recoverAbandonedInstall(deviceInstallRestriction(applicationContext, settings))) {
                Log.i(TAG, "put back the install restriction of an abandoned update")
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "install restriction check failed", e)
        }
        try {
            settings.pendingEnrolCode?.let { code ->
                val outcome = Enroller(backend, settings).enrol(code, Build.MODEL)
                Log.i(TAG, "enrolment from setup code: $outcome")
                // Enrolment starts an hour of setup mode; the protections are re-applied below.
                if (outcome == Enroller.Outcome.ENROLLED) SetupModeWorker.scheduleEnd(applicationContext, settings.setupModeUntil)
                when (outcome) {
                    Enroller.Outcome.OFFLINE, Enroller.Outcome.TRY_LATER, Enroller.Outcome.SERVER_ERROR -> return Result.retry()
                    // The status screen offers "Enter setup code" from here on.
                    else -> settings.pendingEnrolCode = null
                }
            }
            val gateway = AndroidDevicePolicyGateway(applicationContext)
            val policy = PhoneSchedule.policy(applicationContext, settings, gateway)
            val setupModeChanged = {
                SetupModeWorker.reapply(applicationContext)
                SetupModeWorker.scheduleEnd(applicationContext, settings.setupModeUntil)
            }
            val installApproved: (String, Int) -> Unit = { name, minutes ->
                SetupModeWorker.reapply(applicationContext)
                SetupModeWorker.scheduleInstallApprovalEnd(applicationContext, settings.installApprovedUntil)
                SetupModeWorker.scheduleInstallApprovalCheck(applicationContext)
                try {
                    InstallApprovedNotification.show(applicationContext, name, minutes)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "approval notice not shown", e)
                }
            }
            val released: () -> Unit = {
                policy.release().forEach { Log.w(TAG, "release step failed: $it") }
                // Clearing always-on does not stop an established VPN: close the tunnel now.
                try {
                    DataFirewall.release()
                } catch (e: RuntimeException) {
                    Log.w(TAG, "release: stopping the data firewall failed", e)
                }
                try {
                    cancelAll(applicationContext)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "release: cancelling the jobs failed", e)
                }
                Log.i(TAG, "released: Novrin no longer controls this phone")
            }
            try {
                DataFirewall.enqueueUsage(applicationContext, settings)
            } catch (e: RuntimeException) {
                Log.w(TAG, "data usage upload not queued", e)
            }
            val alerts = TamperAlerts(settings, ParentSms(settings, AndroidSmsSender(applicationContext)), phoneLabel = Build.MODEL)
            val outcome = SyncEngine(backend, settings, policy, Clock(System::currentTimeMillis), ::battery, { policy.isUninstallBlocked() },
                ::isMetered, setupModeChanged, released, AndroidAppSource(applicationContext), AndroidLocator(applicationContext, gateway, policy::turnOnLocation),
                installApproved = installApproved, installedPackages = gateway::installedPackages, onTamper = { alerts.raise(TamperKind.BAD_COMMAND_SIGNATURE) }).cycle()
            // Tamper alerts still queued (refused for no service, or put back when the radio reported a failed send) go
            // now; never after a release. Outside SyncLock: TamperAlerts has its own lock.
            if (outcome != SyncEngine.Outcome.RELEASED) try { alerts.flush() } catch (e: RuntimeException) { Log.w(TAG, "tamper alerts not sent", e) }
            Log.i(TAG, "sync: $outcome")
            watchSafeBrowsing(outcome, gateway, settings)
            // A data command or new rules may change what the firewall blocks.
            if (outcome != SyncEngine.Outcome.RELEASED) DataFirewall.evaluateAsync(applicationContext)
        } catch (e: RuntimeException) {
            Log.w(TAG, "sync failed", e)
        }
        return Result.success()
    }

    /** An offline sync while a network is connected may be safe browsing's Private DNS failing: probe it. Never throws. */
    private fun watchSafeBrowsing(outcome: SyncEngine.Outcome, gateway: AndroidDevicePolicyGateway, settings: Settings) {
        try {
            val network = (applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetwork
            val watch = SafeBrowsingWatch(gateway, settings, Clock(System::currentTimeMillis))
            if (outcome == SyncEngine.Outcome.OK) watch.syncOk()
            if (outcome == SyncEngine.Outcome.OFFLINE && network != null) {
                Log.i(TAG, "safe browsing check: " + watch.syncOffline(java.net.URL(BuildConfig.SUPABASE_URL).host, AndroidDnsProbe(network)))
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "safe browsing check failed", e)
        }
    }

    private fun battery(): Int? =
        (applicationContext.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }

    private fun isMetered(): Boolean =
        (applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered

    private fun isUnmetered(): Boolean {
        val cm = applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.activeNetwork != null && !cm.isActiveNetworkMetered
    }

    companion object {
        private const val TAG = "NovrinSync"
        private const val PERIODIC = "novrin-sync-periodic"
        private const val FAST = "novrin-sync-wifi"
        private const val NOW = "novrin-sync-now"
        private const val KEY_FAST = "fast"

        fun backend(settings: Settings) =
            Backend(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_KEY, UrlConnectionHttp(), Clock(System::currentTimeMillis), settings)

        private fun connected(type: NetworkType) = Constraints.Builder().setRequiredNetworkType(type).build()

        /** Starts the 15-minute job (kept if already scheduled) and a sync as soon as there is a network. */
        fun syncNow(context: Context) {
            val wm = WorkManager.getInstance(context)
            // UPDATE, not KEEP: a phone that already has the job gets the constraint dropped too; its schedule is kept.
            wm.enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).build(),
            )
            wm.enqueueUniqueWork(
                NOW, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(connected(NetworkType.CONNECTED)).build(),
            )
            // Boot, provisioning and enrolment all come through here: also check for an app update (Wi-Fi only).
            UpdateWorker.schedule(context)
            DataFirewallWorker.schedule(context)
        }

        /** After a release: every job of the app (sync, update, setup-mode end) is cancelled. */
        fun cancelAll(context: Context) {
            val wm = WorkManager.getInstance(context)
            for (name in listOf(PERIODIC, FAST, NOW)) wm.cancelUniqueWork(name)
            UpdateWorker.cancel(context)
            SetupModeWorker.cancelEnd(context)
            DataFirewallWorker.cancel(context)
        }

        /** The Wi-Fi loop. From inside the loop the next run is appended (REPLACE would cancel the running one). */
        private fun scheduleFast(context: Context, renew: Boolean) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setInitialDelay(60, TimeUnit.SECONDS)
                .setConstraints(connected(NetworkType.UNMETERED))
                .setInputData(workDataOf(KEY_FAST to true))
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                FAST, if (renew) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP, request,
            )
        }
    }
}
