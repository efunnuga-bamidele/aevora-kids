package org.novrin.kids.sync

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.novrin.kids.R
import org.novrin.kids.ui.MainActivity

/**
 * Tells the child a parent approved their ask: "Approved: you can install <name> now, for N minutes." Built like the
 * setup notification ([org.novrin.kids.setup.PairingCodeNotification]); Device Owner grants POST_NOTIFICATIONS, and
 * if it is missing anyway nothing is shown (the install window opens regardless).
 */
object InstallApprovedNotification {
    private const val CHANNEL = "approvals"
    private const val NOTIFICATION_ID = 3

    fun show(context: Context, appName: String, minutes: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH).setName("Approvals").build(),
        )
        val text = InstallAsk.approvedText(appName, minutes)
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_check)
            .setContentTitle("Novrin")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(minutes * 60_000L)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }
}
