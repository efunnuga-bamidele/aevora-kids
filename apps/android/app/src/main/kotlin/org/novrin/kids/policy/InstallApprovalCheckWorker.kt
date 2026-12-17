package org.novrin.kids.policy

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import java.util.concurrent.TimeUnit

/**
 * While a parent's install approval is open, checks every [INTERVAL_MINUTES] minutes for a new app against the window's
 * snapshot ([PolicyManager.endInstallApprovalIfNewApp]) and re-applies the protections once it ends. The package receiver
 * ends it at once but only while the process lives; this bounds what a dead receiver lets in. A chain of one-off jobs,
 * each enqueuing the next while the window is open (periodic work cannot run more often than every 15 minutes).
 */
class InstallApprovalCheckWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val settings = Settings(KeystoreStore(applicationContext))
            val ended = PolicyManager(AndroidDevicePolicyGateway(applicationContext), settings).endInstallApprovalIfNewApp()
            if (ended || !settings.isInstallApproved(System.currentTimeMillis())) {
                Log.i(TAG, "install approval over: protections re-applied: ${SetupModeWorker.reapply(applicationContext)}")
            } else {
                // Runs after this job ends: REPLACE here would cancel this running job.
                enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "install approval check failed", e)
        }
        Result.success()
    }

    companion object {
        private const val TAG = "NovrinPolicy"
        private const val CHECK = "novrin-install-approval-check"
        const val INTERVAL_MINUTES = 3L

        /** Starts the chain when a window opens, replacing one left from an earlier approval. */
        fun start(context: Context) = enqueue(context, ExistingWorkPolicy.REPLACE)

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(CHECK)
        }

        private fun enqueue(context: Context, policy: ExistingWorkPolicy) {
            val request = OneTimeWorkRequestBuilder<InstallApprovalCheckWorker>()
                .setInitialDelay(INTERVAL_MINUTES, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(CHECK, policy, request)
        }
    }
}
