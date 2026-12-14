package org.novrin.parent.notify

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.novrin.parent.MainActivity
import org.novrin.parent.R
import org.novrin.parent.Tab
import org.novrin.parent.ui.AppDeps
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Every 15 minutes on a connected network: notifies the parent of requests waiting that were not notified before. */
class RequestsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val deps = AppDeps.get(applicationContext as Application)
        val notifier = RequestNotifier(
            signedIn = { deps.supabase.session() != null },
            source = deps.requests,
            notified = FileNotifiedIds(File(applicationContext.noBackupFilesDir, "notified_requests.txt")),
            post = ::post,
        )
        return try {
            notifier.run()
            Result.success()
        } catch (_: IOException) {
            Result.retry()
        } catch (_: Exception) {
            Result.success()
        }
    }

    private fun post(id: String, title: String, text: String) {
        val ctx = applicationContext
        val manager = NotificationManagerCompat.from(ctx)
        ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Requests from your children", NotificationManager.IMPORTANCE_DEFAULT))
        val allowed = mayNotify(
            sdkInt = Build.VERSION.SDK_INT,
            permissionGranted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            appEnabled = manager.areNotificationsEnabled(),
            channelEnabled = manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE,
        )
        if (!allowed) return
        // Tapping opens the Requests tab: the site's /requests link, handled by MainActivity.
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(Tab.REQUESTS.siteUrl), ctx, MainActivity::class.java)
        val tap = PendingIntent.getActivity(ctx, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .apply { if (text.isNotEmpty()) setContentText(text) }
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        manager.notify(id.hashCode(), n)
    }

    companion object {
        private const val CHANNEL = "requests"

        /** Keeps one periodic check scheduled (an existing one is left as it is). */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<RequestsWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("requests-check", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
