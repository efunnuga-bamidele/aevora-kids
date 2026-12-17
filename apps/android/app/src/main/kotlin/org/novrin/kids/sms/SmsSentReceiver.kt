package org.novrin.kids.sms

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * The radio's result for an SMS the app sent ([AndroidSmsSender]). Reached only through the app's own explicit,
 * immutable PendingIntent. A tamper alert that was not sent goes back in the alert queue ([TamperAlerts.onSent]).
 */
class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val to = intent.getStringExtra(EXTRA_TO) ?: return
        val text = intent.getStringExtra(EXTRA_TEXT) ?: return
        val kind = intent.getStringExtra(EXTRA_KIND)?.let { k -> SmsKind.entries.firstOrNull { it.name == k } }
        val raisedAt = intent.getLongExtra(EXTRA_RAISED, 0L)
        val ok = resultCode == Activity.RESULT_OK
        if (ok || kind != SmsKind.ALERT) return
        val code = resultCode
        val app = context.applicationContext
        SmsThread.run(goAsync()) {
            try {
                // The number and the text are never logged.
                val requeued = TamperAlerts.onSent(Settings(KeystoreStore(app)), kind, to, text, ok, raisedAt)
                Log.i(TAG, "tamper alert not sent (result $code); queued again: $requeued")
            } catch (e: RuntimeException) {
                Log.w(TAG, "tamper alert not sent and not queued again", e)
            }
        }
    }

    companion object {
        const val EXTRA_TO = "org.novrin.kids.sms.TO"
        const val EXTRA_TEXT = "org.novrin.kids.sms.TEXT"
        const val EXTRA_RAISED = "org.novrin.kids.sms.RAISED"
        const val EXTRA_KIND = "org.novrin.kids.sms.KIND"
        private const val TAG = "NovrinSms"
    }
}

/**
 * One background thread for all SMS work (commands and sent results), in arrival order. The broadcast is kept alive
 * ([BroadcastReceiver.goAsync]) until [block] is done, and always finished.
 */
internal object SmsThread {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "novrin-sms") }

    fun run(pending: BroadcastReceiver.PendingResult, block: () -> Unit) {
        executor.execute {
            try {
                block()
            } finally {
                pending.finish()
            }
        }
    }
}
