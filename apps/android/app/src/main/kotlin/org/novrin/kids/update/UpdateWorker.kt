package org.novrin.kids.update

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
import org.novrin.kids.BuildConfig
import org.novrin.kids.policy.AndroidDevicePolicyGateway
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import org.novrin.kids.sync.UrlConnectionHttp
import java.io.File
import java.io.IOException
import java.net.URL
import java.net.URLConnection
import java.util.concurrent.TimeUnit

/**
 * Self-update (docs/ANDROID_PROVISIONING.md, "Automatic updates"): a daily job and one check after boot or
 * enrolment, both only on an unmetered network (Wi-Fi), never on mobile data. See [Updater].
 */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        try {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            // The network WorkManager started the job on (UNMETERED constraint), else the active one. Every request,
            // GitHub's redirect to its download host included, goes over it: losing Wi-Fi fails the run instead of
            // moving it onto mobile data.
            val net = network ?: cm.activeNetwork
            val open: (URL) -> URLConnection = { url -> net?.openConnection(url) ?: throw IOException("no network") }
            val outcome = Updater(
                http = UrlConnectionHttp(open = open),
                downloader = UrlConnectionDownloader(open = open),
                installer = PackageInstallerApkInstaller(app),
                installedVersionName = BuildConfig.VERSION_NAME,
                cacheDir = File(app.noBackupFilesDir, "cache"),
                isDeviceOwner = { AndroidDevicePolicyGateway(app).isDeviceOwner },
                isUnmetered = { net != null && isUnmetered(cm, net) },
                restriction = deviceInstallRestriction(app, Settings(KeystoreStore(app))),
            ).run { Log.i(TAG, it) }
            Log.i(TAG, "update check: $outcome")
        } catch (e: RuntimeException) {
            Log.w(TAG, "update check failed", e)
        }
        // The daily job is the retry.
        Result.success()
    }

    companion object {
        private const val TAG = "NovrinUpdate"
        private const val DAILY = "novrin-update-daily"
        private const val NOW = "novrin-update-now"

        /** Null capabilities: the network is gone. */
        private fun isUnmetered(cm: ConnectivityManager, net: Network): Boolean =
            cm.getNetworkCapabilities(net)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true

        fun cancel(context: Context) {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(DAILY)
            wm.cancelUniqueWork(NOW)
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
