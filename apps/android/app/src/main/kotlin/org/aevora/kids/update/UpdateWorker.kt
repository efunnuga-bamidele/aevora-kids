package org.aevora.kids.update

import android.content.Context
import android.net.ConnectivityManager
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.aevora.kids.BuildConfig
import org.aevora.kids.policy.AndroidDevicePolicyGateway
import org.aevora.kids.sync.UrlConnectionHttp
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Self-update (docs/ANDROID_PROVISIONING.md, "Automatic updates"): a daily job and one check after boot or
 * enrolment, both only on an unmetered network (Wi-Fi), never on mobile data. See [Updater].
 */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        try {
            val outcome = Updater(
                http = UrlConnectionHttp(),
                downloader = UrlConnectionDownloader(),
                installer = PackageInstallerApkInstaller(app),
                installedVersionName = BuildConfig.VERSION_NAME,
                cacheDir = File(app.noBackupFilesDir, "cache"),
                isDeviceOwner = { AndroidDevicePolicyGateway(app).isDeviceOwner },
                isUnmetered = { isUnmetered(app) },
            ).run { Log.i(TAG, it) }
            Log.i(TAG, "update check: $outcome")
        } catch (e: RuntimeException) {
            Log.w(TAG, "update check failed", e)
        }
        // The daily job is the retry.
        Result.success()
    }

    companion object {
        private const val TAG = "AevoraUpdate"
        private const val DAILY = "aevora-update-daily"
        private const val NOW = "aevora-update-now"

        private fun isUnmetered(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            return cm.activeNetwork != null && !cm.isActiveNetworkMetered
        }

        /** Starts the daily check (kept if already scheduled) and one check as soon as Wi-Fi is available. */
        fun schedule(context: Context) {
            val wifi = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build()
            val wm = WorkManager.getInstance(context)
            wm.enqueueUniquePeriodicWork(
                DAILY, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<UpdateWorker>(1, TimeUnit.DAYS).setConstraints(wifi).build(),
            )
            // KEEP: a check still waiting for Wi-Fi is not restarted.
            wm.enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<UpdateWorker>().setConstraints(wifi).build())
        }
    }
}
