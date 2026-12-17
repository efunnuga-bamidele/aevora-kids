package org.novrin.kids.sms

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import org.novrin.kids.data.DataDecisions
import org.novrin.kids.store.Settings
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** What an SMS is: a STATUS reply (never retried) or a tamper alert (re-queued when the radio reports a failure). */
enum class SmsKind { STATUS, ALERT }

/**
 * Hands one SMS to the phone; false when the phone refused it at once (no permission, no service). True means only
 * "handed over": the radio reports the real result later, and a failed [SmsKind.ALERT] goes back in the alert queue
 * ([SmsSentReceiver], [TamperAlerts.onSent]). Behind an interface so tests never touch SmsManager.
 */
fun interface SmsSender {
    fun send(to: String, text: String, kind: SmsKind): Boolean

    /** As above; [raisedAt] (epoch millis, 0 if unknown) is when a tamper alert was raised, passed on to the sent result. */
    fun send(to: String, text: String, kind: SmsKind, raisedAt: Long): Boolean = send(to, text, kind)
}

/**
 * The only way the app sends an SMS: to a number in [Settings.parentNumbers] and nowhere else, as one GSM-7 message of
 * at most [SmsText.MAX] characters. Every other number is refused before [sender] is called.
 */
class ParentSms(private val settings: Settings, private val sender: SmsSender) {
    fun send(to: String, text: String, kind: SmsKind, raisedAt: Long = 0L): Boolean {
        if (to !in settings.parentNumbers) return false
        return try {
            sender.send(to, SmsText.clean(text), kind, raisedAt)
        } catch (e: RuntimeException) {
            false
        }
    }
}

/** Whether to hand an SMS to the radio now. Airplane mode, or no SIM ready in any slot, means no service. */
object SmsService {
    fun canTry(airplaneMode: Boolean, anySimReady: Boolean): Boolean = !airplaneMode && anySimReady
}

/**
 * SmsManager, with a sent-result [PendingIntent] to [SmsSentReceiver]. Fails (false) without SEND_SMS, which the app
 * grants itself as Device Owner, and without service ([SmsService.canTry]; needs no extra permission).
 */
class AndroidSmsSender(context: Context) : SmsSender {
    private val app = context.applicationContext

    override fun send(to: String, text: String, kind: SmsKind): Boolean = send(to, text, kind, 0L)

    override fun send(to: String, text: String, kind: SmsKind, raisedAt: Long): Boolean {
        if (app.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return false
        if (!SmsService.canTry(airplaneMode(), anySimReady())) return false
        val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            app.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION") // getSystemService(SmsManager) needs API 31; minSdk is 29
            SmsManager.getDefault()
        } ?: return false
        sms.sendTextMessage(to, null, text, sentIntent(to, text, kind, raisedAt), null)
        return true
    }

    private fun airplaneMode(): Boolean =
        SystemSettings.Global.getInt(app.contentResolver, SystemSettings.Global.AIRPLANE_MODE_ON, 0) != 0

    /** True when unsure: the sent result still catches a failure. */
    private fun anySimReady(): Boolean = try {
        val tm = app.getSystemService(TelephonyManager::class.java) ?: return true
        @Suppress("DEPRECATION") // activeModemCount needs API 30; minSdk is 29
        val slots = tm.phoneCount.coerceAtLeast(1)
        (0 until slots).any { tm.getSimState(it) == TelephonyManager.SIM_STATE_READY }
    } catch (e: RuntimeException) {
        true
    }

    /**
     * One-shot, immutable, explicit, with its own request code and its own unique data URI, so no two messages ever
     * share (or overwrite) one, even across a process restart that resets the request codes.
     */
    private fun sentIntent(to: String, text: String, kind: SmsKind, raisedAt: Long): PendingIntent {
        val code = REQUEST_CODES.incrementAndGet()
        val intent = Intent(app, SmsSentReceiver::class.java)
            .setData(Uri.parse("novrin-sms://sent/$code/${UUID.randomUUID()}"))
            .putExtra(SmsSentReceiver.EXTRA_RAISED, raisedAt)
            .putExtra(SmsSentReceiver.EXTRA_TO, to)
            .putExtra(SmsSentReceiver.EXTRA_TEXT, text)
            .putExtra(SmsSentReceiver.EXTRA_KIND, kind.name)
        return PendingIntent.getBroadcast(app, code, intent,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
    }

    private companion object {
        /** Seeded from the clock, so a new process does not reuse the codes of messages still waiting for a result. */
        val REQUEST_CODES = AtomicInteger((System.currentTimeMillis() / 1000).toInt())
    }
}

/** Plain-text SMS rules shared by the status reply and the tamper alerts. */
object SmsText {
    /** One GSM-7 SMS. */
    const val MAX = 160

    /**
     * The printable characters of the GSM 03.38 basic set, one septet each. Not the ones that need the escape table
     * (`[ ] { } \\ ^ ~ |` and the euro sign), nor the backtick, nor control characters: any of those, an emoji or a tick
     * would cost two septets or force UCS-2 and 70-character parts.
     */
    private const val GSM_BASIC = "@\u00a3\$\u00a5\u00e8\u00e9\u00f9\u00ec\u00f2\u00c7\u00d8\u00f8\u00c5\u00e5" +
        "\u0394_\u03a6\u0393\u039b\u03a9\u03a0\u03a8\u03a3\u0398\u039e\u00c6\u00e6\u00df\u00c9" +
        " !\"#\u00a4%&'()*+,-./0123456789:;<=>?\u00a1ABCDEFGHIJKLMNOPQRSTUVWXYZ\u00c4\u00d6\u00d1\u00dc\u00a7\u00bf" +
        "abcdefghijklmnopqrstuvwxyz\u00e4\u00f6\u00f1\u00fc\u00e0"

    /** Keeps only [GSM_BASIC] characters (others are dropped), cut to [MAX]. */
    fun clean(text: String): String = text.filter { it in GSM_BASIC }.take(MAX)
}

/** What the phone knows for a STATUS reply (SHARED_RULES.md 1.3). */
data class StatusSnapshot(
    val locked: Boolean,
    /** A BEDTIME command or a bedtime slot is in force. */
    val bedtime: Boolean,
    val funMinutesUsed: Int,
    /** Null when fun time is unlimited or unknown. */
    val funMinutesLeft: Int?,
    val dataOff: Boolean,
    /** Mobile data used today (Africa/Lagos), in MB; null when the phone will not say. */
    val mobileMbToday: Long?,
    val battery: Int?,
    /** Device Owner protections on (uninstall blocked); null when unknown. */
    val isProtected: Boolean?,
    /** Epoch millis of the last complete rules fetch from the cloud; 0 when never. */
    val lastSyncMillis: Long,
)

object StatusText {
    private val HH_MM = DateTimeFormatter.ofPattern("HH:mm")

    /** e.g. "Novrin: LOCKED. Fun 20 min used, 40 left. Data ON, 35 MB today. Battery 80%. Protected yes. Synced 14:05" */
    fun build(s: StatusSnapshot): String {
        val mode = when {
            s.locked -> "LOCKED"
            s.bedtime -> "BEDTIME"
            else -> "UNLOCKED"
        }
        val funTime = "Fun ${s.funMinutesUsed} min used" + (s.funMinutesLeft?.let { ", $it left" } ?: "")
        val data = "Data ${if (s.dataOff) "OFF" else "ON"}, ${s.mobileMbToday?.toString() ?: "?"} MB today"
        val battery = "Battery ${s.battery?.let { "$it%" } ?: "?"}"
        val prot = "Protected ${when (s.isProtected) { true -> "yes"; false -> "NO"; null -> "?" }}"
        val synced = if (s.lastSyncMillis <= 0L) "Never synced" else
            "Synced " + HH_MM.format(Instant.ofEpochMilli(s.lastSyncMillis).atZone(DataDecisions.LAGOS))
        return SmsText.clean("Novrin: $mode. $funTime. $data. $battery. $prot. $synced")
    }
}
