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
import org.novrin.kids.update.Updater
import org.novrin.kids.update.deviceInstallRestriction
import java.util.concurrent.TimeUnit

/**
 * Ends setup mode on time ([Settings.isSetupMode]): a one-off job at [Settings.setupModeUntil] re-applies the
 * protections, so USB debugging and account changes are blocked again without anyone opening the app. The periodic
 * sync re-applies them too ([reapply]), in case this job is lost or late.
 */
class SetupModeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "setup mode ended: protections re-applied: ${reapply(applicationContext)}")
        } catch (e: RuntimeException) {
            Log.w(TAG, "re-applying the protections failed", e)
        }
        Result.success()
    }

    companion object {
        private const val TAG = "NovrinPolicy"
        private const val END = "novrin-setup-mode-end"
        private const val INSTALL_END = "novrin-install-approval-end"

        /** Runs a little after the end, so the clock is past [Settings.setupModeUntil] when the job starts. */
        private const val MARGIN_MS = 5_000L

        /**
         * Re-applies the protections (a no-op unless Device Owner). Skipped while a self-update runs in this process or
         * holds the install restriction lifted: the update's own restore re-applies them all when the install ends.
         */
        fun reapply(context: Context): Boolean = Updater.unlessUpdating { reapplyHoldingUpdateLock(context) }

        /** [reapply]'s work, for a caller already holding the update lock ([Updater.nowOrAfterUpdate]). */
        fun reapplyHoldingUpdateLock(context: Context): Boolean =
            deviceInstallRestriction(context, Settings(KeystoreStore(context))).reapplyUnlessInstalling()

        fun cancelEnd(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(END)
            WorkManager.getInstance(context).cancelUniqueWork(INSTALL_END)
            InstallApprovalCheckWorker.cancel(context)
        }

        /** Starts the new-app check that runs while an install approval is open ([InstallApprovalCheckWorker]). */
        fun scheduleInstallApprovalCheck(context: Context) = InstallApprovalCheckWorker.start(context)

        /**
         * Ends a parent's install approval on time ([Settings.installApprovedUntil]) the same way: a re-apply just after
         * it puts the install restriction back. Boot and every sync re-apply too, so a lost job still ends it.
         */
        fun scheduleInstallApprovalEnd(context: Context, until: Long, now: Long = System.currentTimeMillis()) =
            schedule(context, INSTALL_END, until, now)

        /** Schedules [reapply] for [until] (epoch millis), replacing an earlier schedule. Nothing if [until] has passed. */
        fun scheduleEnd(context: Context, until: Long, now: Long = System.currentTimeMillis()) = schedule(context, END, until, now)

        private fun schedule(context: Context, name: String, until: Long, now: Long) {
            if (until <= now) return
            val request = OneTimeWorkRequestBuilder<SetupModeWorker>()
                .setInitialDelay(until - now + MARGIN_MS, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
