package org.novrin.kids.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Build
import android.provider.Telephony
import android.util.Log
import org.novrin.kids.data.DataDecisions
import org.novrin.kids.data.DataFirewall
import org.novrin.kids.policy.PolicyManager
import org.novrin.kids.rules.ScheduleMode
import org.novrin.kids.policy.PhoneSchedule
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings

/** Receives every incoming SMS; [SmsCommandProcessor] decides whether it is a parent's command. */
class SmsCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val app = context.applicationContext
        // Off the main thread: the store's Keystore work, the schedule and the data-usage query can take seconds.
        SmsThread.run(goAsync()) {
            try {
                handle(app, intent)
            } catch (e: RuntimeException) {
                Log.w(TAG, "SMS not handled", e) // never the sender or the body
            }
        }
    }

    private fun handle(context: Context, intent: Intent) {
        val parts = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (parts.isEmpty()) return
        val sender = parts[0].originatingAddress ?: return
        val body = parts.joinToString("") { it.messageBody ?: "" }

        val settings = Settings(KeystoreStore(context))
        // BEDTIME, BONUS and UNLOCK re-apply the schedule, which re-arms its alarm and tick.
        val policy = PhoneSchedule.policy(context, settings)
        val sms = ParentSms(settings, AndroidSmsSender(context))
        val outcome = SmsCommandProcessor(settings, policy, System::currentTimeMillis, sms, { status(context, settings, policy) },
            TamperAlerts(settings, sms, phoneLabel = Build.MODEL)).process(sender, body)
        // DATA ON/OFF/+N may change what the firewall blocks.
        if (outcome != SmsCommandProcessor.Outcome.IgnoredNotParent) DataFirewall.evaluateAsync(context)
        // Never log the sender or body of a non-parent message.
        if (outcome != SmsCommandProcessor.Outcome.IgnoredNotParent) Log.i(TAG, "SMS command: $outcome")
    }

    /** Only after a valid STATUS code. Never throws: a field the phone cannot read shows as "?". */
    private fun status(context: Context, settings: Settings, policy: PolicyManager): StatusSnapshot? = try {
        val shown = try { policy.applySchedule() } catch (e: RuntimeException) { null }
        val today = DataDecisions.lagosDate(System.currentTimeMillis())
        StatusSnapshot(
            locked = settings.locked,
            bedtime = settings.bedtime || shown?.mode == ScheduleMode.BEDTIME,
            funMinutesUsed = settings.funMinutesUsed(today),
            funMinutesLeft = shown?.funMinutesLeft,
            dataOff = settings.dataOff,
            mobileMbToday = DataFirewall.mobileMbToday(context),
            battery = (context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 },
            isProtected = try { policy.isUninstallBlocked() } catch (e: RuntimeException) { null },
            lastSyncMillis = settings.rulesFetchedAt,
        )
    } catch (e: RuntimeException) {
        null
    }

    private companion object {
        const val TAG = "NovrinSms"
    }
}
