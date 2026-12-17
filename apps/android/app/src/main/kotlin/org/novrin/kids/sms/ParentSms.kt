package org.novrin.kids.sms

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import org.novrin.kids.data.DataDecisions
import org.novrin.kids.store.Settings
import java.time.Instant
import java.time.format.DateTimeFormatter

/** Sends one SMS; false when the phone refused it. Behind an interface so tests never touch SmsManager. */
fun interface SmsSender {
    fun send(to: String, text: String): Boolean
}

/**
 * The only way the app sends an SMS: to a number in [Settings.parentNumbers] and nowhere else, as one plain-ASCII
 * message of at most [SmsText.MAX] characters. Every other number is refused before [sender] is called.
 */
class ParentSms(private val settings: Settings, private val sender: SmsSender) {
    fun send(to: String, text: String): Boolean {
        if (to !in settings.parentNumbers) return false
        return try {
            sender.send(to, SmsText.clean(text))
        } catch (e: RuntimeException) {
            false
        }
    }
}

/** SmsManager. Fails (false) without SEND_SMS, which the app grants itself as Device Owner. */
class AndroidSmsSender(context: Context) : SmsSender {
    private val app = context.applicationContext

    override fun send(to: String, text: String): Boolean {
        if (app.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) return false
        val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            app.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION") // getSystemService(SmsManager) needs API 31; minSdk is 29
            SmsManager.getDefault()
        } ?: return false
        sms.sendTextMessage(to, null, text, null, null)
        return true
    }
}

/** Plain-text SMS rules shared by the status reply and the tamper alerts. */
object SmsText {
    /** One GSM-7 SMS. */
    const val MAX = 160

    /** Printable ASCII only (no emoji or tick, which would force UCS-2 and 70-character parts), cut to [MAX]. */
    fun clean(text: String): String = text.filter { it in ' '..'~' }.take(MAX)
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
