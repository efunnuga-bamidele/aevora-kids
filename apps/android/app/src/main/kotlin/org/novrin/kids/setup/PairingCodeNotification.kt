package org.novrin.kids.setup

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.novrin.kids.R
import org.novrin.kids.ui.MainActivity

/**
 * A notification with a reply box for the Wireless debugging pairing code. On many phones the pairing dialog closes
 * when Settings leaves the screen, so the code is typed from the notification shade while Settings stays in front.
 * The code reaches only this app (a receiver registered at runtime, not exported) and is never logged.
 */
class PairingCodeNotification(
    context: Context,
    private val scope: CoroutineScope,
    private val pair: suspend (String) -> Checklist,
) {
    private val context = context.applicationContext
    private val manager = NotificationManagerCompat.from(this.context)
    private val action = "${this.context.packageName}.PAIRING_CODE"
    private var receiver: BroadcastReceiver? = null
    private var paired = false

    /** Shows the code box; false when notifications are off for Novrin (the in-app field is the fallback). */
    fun show(): Boolean {
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH).setName("Setup").build(),
        )
        val channelOff = manager.getNotificationChannelCompat(CHANNEL)?.importance == NotificationManagerCompat.IMPORTANCE_NONE
        if (!manager.areNotificationsEnabled() || channelOff) return false
        if (receiver == null) {
            val r = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    onReply(RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE))
                }
            }
            ContextCompat.registerReceiver(context, r, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            receiver = r
        }
        paired = false
        post("Type the pairing code here", withReply = true)
        return true
    }

    private fun onReply(code: CharSequence?) {
        // Until the notification is posted again the shade shows a spinner; the box goes while the code is checked.
        post("Checking the code...", withReply = false)
        scope.launch {
            val reply = replyToPairingCode(code, pair)
            if (receiver == null) return@launch // cancelled meanwhile
            if (reply.paired) {
                paired = true
                unregister()
            }
            post(reply.text, withReply = !reply.paired)
        }
    }

    /** Back in Novrin after pairing: the "Paired" notice has done its job. */
    fun dismissIfPaired() {
        if (paired) cancel()
    }

    /** Removes the notification and stops listening for codes. */
    fun cancel() {
        manager.cancel(NOTIFICATION_ID)
        unregister()
        paired = false
    }

    private fun unregister() {
        receiver?.let { context.unregisterReceiver(it) }
        receiver = null
    }

    private fun post(text: String, withReply: Boolean) {
        // The permission may have been taken back since show(); then there is nothing to update.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_key)
            .setContentTitle("Novrin setup")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setOngoing(withReply)
            .setAutoCancel(!withReply)
        if (withReply) {
            // RemoteInput fills in the typed text, so this PendingIntent must be mutable; the Intent names this app.
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val send = PendingIntent.getBroadcast(
                context, 0, Intent(action).setPackage(context.packageName), mutable or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val input = RemoteInput.Builder(KEY_CODE).setLabel("6 numbers").build()
            builder.addAction(
                NotificationCompat.Action.Builder(R.drawable.ic_key, "Enter code", send)
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(false)
                    .build(),
            )
        }
        manager.notify(NOTIFICATION_ID, builder.build())
    }

    private companion object {
        const val CHANNEL = "setup"
        const val NOTIFICATION_ID = 1
        const val KEY_CODE = "pairing_code"
    }
}
