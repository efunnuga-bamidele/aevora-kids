package org.novrin.kids.data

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
import org.novrin.kids.rules.DataWarning
import org.novrin.kids.ui.MainActivity
import kotlin.math.floor
import kotlin.math.roundToLong

/** The child-facing words for a [DataWarning]. Pure, for JVM tests. */
object DataWarningText {
    const val TITLE = "Mobile data"

    /** [appLabel] names the app of a per-app warning (its package name when the label is unknown). */
    fun text(w: DataWarning, appLabel: String? = null): String = when (w.kind) {
        DataWarning.Kind.WARN_80 ->
            "You have used most of today's mobile data (${floor(w.usedMb).toLong()} of ${mb(w.limitMb)} MB). Save the rest for what matters."
        DataWarning.Kind.DAILY_LIMIT -> "Today's mobile data is used up. $STILL_WORKS It comes back tomorrow."
        DataWarning.Kind.WEEKLY_LIMIT -> "This week's mobile data is used up. $STILL_WORKS It comes back on Monday."
        DataWarning.Kind.MONTHLY_LIMIT -> "This month's mobile data is used up. $STILL_WORKS It comes back on the 1st of next month."
        DataWarning.Kind.PER_APP_LIMIT -> "${appLabel ?: w.app} has used all of its mobile data for today."
    }

    /** What the data firewall never blocks: this app, calls and SMS (SHARED_RULES.md 3.2); Wi-Fi is not limited. */
    private const val STILL_WORKS = "Novrin, calls and text messages still work, and so does Wi-Fi."

    private fun mb(v: Double): String = if (v == floor(v)) v.toLong().toString() else v.roundToLong().toString()
}

/** Shows [DataWarning]s on the "Mobile data" channel. Nothing is shown when notifications are off for Novrin. */
object DataWarningNotification {
    private const val CHANNEL = "data"
    /** Notifications are told apart by tag (one per kind, one per app); the pairing notice uses ids 1 and 2. */
    private const val NOTIFICATION_ID = 10

    /** True when every warning was posted (also when there are none); false when notifications are off. */
    fun show(context: Context, warnings: List<DataWarning>): Boolean {
        if (warnings.isEmpty()) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT).setName("Mobile data").build(),
        )
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        for (w in warnings) {
            val text = DataWarningText.text(w, w.app?.let { label(context, it) })
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_warning)
                .setContentTitle(DataWarningText.TITLE)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            manager.notify(listOfNotNull("data", w.kind.wire, w.app).joinToString(":"), NOTIFICATION_ID, notification)
        }
        return true
    }

    private fun label(context: Context, pkg: String): String? = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }
}
