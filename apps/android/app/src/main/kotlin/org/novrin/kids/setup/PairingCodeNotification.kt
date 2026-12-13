package org.novrin.kids.setup

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.novrin.kids.R
import org.novrin.kids.ui.MainActivity

/**
 * A notification with a reply box for the Wireless debugging pairing code. On many phones the pairing dialog closes
 * when Settings leaves the screen, so the code is typed from the notification shade while Settings stays in front.
 * One per process ([get]), owned by no screen: the box keeps working after Novrin's screen is closed or the phone
 * kills Novrin in the background. The code reaches only this app ([PairingCodeReceiver], not exported, through an
 * explicit PendingIntent) and is never logged.
 */
class PairingCodeNotification private constructor(context: Context) : PairingNoticeShade {
    private val context = context.applicationContext
    private val manager = NotificationManagerCompat.from(this.context)
    private val box = PairingCodeBox(this) { code -> withContext(Dispatchers.IO) { setupChecklist(this.context).pair(code) } }

    /** Shows the code box; false when notifications are off for Novrin (the in-app field is the fallback). */
    fun show(): Boolean {
        createChannel(context)
        val channelOff = manager.getNotificationChannelCompat(CHANNEL)?.importance == NotificationManagerCompat.IMPORTANCE_NONE
        if (!manager.areNotificationsEnabled() || channelOff) return false
        box.offer()
        return true
    }

    /** Back in Novrin after pairing: the "Paired" notice has done its job. */
    fun dismissIfPaired() = box.dismissIfPaired()

    /** Removes the notification and drops a code still waiting to be paired (Novrin is Device Owner). */
    fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
        box.remove()
    }

    /** [PairingCodeReceiver]: a code is checked here and paired by [PairingCodeWorker]. */
    internal fun onReply(raw: CharSequence?) {
        if (!box.receive(raw)) return
        // Pairing can take longer than a broadcast may run (discovery alone waits up to 8 s, then the checklist is
        // read again), so it runs as a short expedited job, which also keeps a background Novrin alive for it.
        val request = OneTimeWorkRequestBuilder<PairingCodeWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    internal suspend fun pairWaiting() = box.pairWaiting()

    override fun remove() = manager.cancel(NOTIFICATION_ID)

    override fun show(notice: PairingNotice) {
        // The permission may have been taken back since show(); then there is nothing to update.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        createChannel(context)
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_key)
            .setContentTitle("Novrin setup")
            // Collapsed (as a heads-up, and on Samsung) the reply field is hidden, so the short line says how to reach it.
            .setContentText(if (notice.codeBox) SWIPE_DOWN else notice.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notice.text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setOnlyAlertOnce(true)
            .setOngoing(!notice.opensNovrin)
            .setAutoCancel(notice.opensNovrin)
        // While the box is offered (or the code checked) tapping the notification does nothing: opening Novrin would
        // close Settings' pairing dialog, and the old tap started a second Novrin and removed the box.
        if (notice.opensNovrin) builder.setContentIntent(openNovrin())
        if (notice.codeBox) {
            // RemoteInput fills in the typed text, so this PendingIntent must be mutable; the Intent names the receiver.
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val send = PendingIntent.getBroadcast(
                context, 0,
                Intent(context, PairingCodeReceiver::class.java).setAction(PairingCodeReceiver.ACTION),
                mutable or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val input = RemoteInput.Builder(PairingCodeReceiver.KEY_CODE).setLabel("6 numbers").build()
            builder.addAction(
                NotificationCompat.Action.Builder(R.drawable.ic_key, "Enter code", send)
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(false)
                    .build(),
            )
        }
        manager.notify(NOTIFICATION_ID, builder.build())
    }

    /**
     * Brings back the Novrin that is already open (Settings, opened from it, is closed on top of it) instead of
     * starting a second one; starts Novrin if it is gone.
     */
    private fun openNovrin(): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val CHANNEL = "setup"
        private const val NOTIFICATION_ID = 1
        /** Android 11 runs an expedited job as a foreground service, which needs its own short-lived notification. */
        private const val CHECKING_NOTIFICATION_ID = 2
        private const val WORK = "novrin-pairing-code"
        private const val SWIPE_DOWN = "Swipe down on this, then type the 6 numbers"

        @Volatile
        private var instance: PairingCodeNotification? = null

        fun get(context: Context): PairingCodeNotification = instance ?: synchronized(this) {
            instance ?: PairingCodeNotification(context).also { instance = it }
        }

        private fun createChannel(context: Context) = NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_HIGH).setName("Setup").build(),
        )

        internal fun checkingInfo(context: Context): ForegroundInfo {
            createChannel(context)
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_key)
                .setContentTitle("Novrin setup")
                .setContentText(CHECKING_THE_CODE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
            return ForegroundInfo(CHECKING_NOTIFICATION_ID, notification)
        }
    }
}

/** Receives the code typed in the notification. Declared in the manifest, not exported: works with Novrin closed. */
class PairingCodeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        PairingCodeNotification.get(context).onReply(RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE))
    }

    internal companion object {
        const val ACTION = "org.novrin.kids.setup.PAIRING_CODE"
        const val KEY_CODE = "pairing_code"
    }
}

/** Pairs the code [PairingCodeReceiver] accepted and updates the notification with the result. */
class PairingCodeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        PairingCodeNotification.get(applicationContext).pairWaiting()
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = PairingCodeNotification.checkingInfo(applicationContext)
}
