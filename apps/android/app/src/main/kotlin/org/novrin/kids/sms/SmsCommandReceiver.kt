package org.novrin.kids.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import org.novrin.kids.data.DataFirewall
import org.novrin.kids.policy.PhoneSchedule
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings

/** Receives every incoming SMS; [SmsCommandProcessor] decides whether it is a parent's command. */
class SmsCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (parts.isEmpty()) return
        val sender = parts[0].originatingAddress ?: return
        val body = parts.joinToString("") { it.messageBody ?: "" }

        val settings = Settings(KeystoreStore(context))
        // BEDTIME, BONUS and UNLOCK re-apply the schedule, which re-arms its alarm and tick.
        val policy = PhoneSchedule.policy(context, settings)
        val outcome = SmsCommandProcessor(settings, policy).process(sender, body)
        // DATA ON/OFF/+N may change what the firewall blocks.
        if (outcome != SmsCommandProcessor.Outcome.IgnoredNotParent) DataFirewall.evaluateAsync(context)
        // Never log the sender or body of a non-parent message.
        if (outcome != SmsCommandProcessor.Outcome.IgnoredNotParent) Log.i(TAG, "SMS command: $outcome")
    }

    private companion object {
        const val TAG = "NovrinSms"
    }
}
