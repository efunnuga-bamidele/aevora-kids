package org.novrin.kids.sms

import org.novrin.kids.data.DataDecisions
import org.novrin.kids.store.QueuedAlert
import org.novrin.kids.store.Settings
import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * Rate limits for what the phone texts (each SMS costs the child's airtime) and the wrong-code pause
 * (SHARED_RULES.md 1.3). Times are epoch millis; a time more than a day in the future (the clock went back) is
 * forgotten, so a wrong clock cannot silence the phone for long.
 */
object SmsLimits {
    const val DAY_MS = 24 * 60 * 60 * 1000L
    const val REPLY_GAP_MS = 60_000L
    const val REPLIES_PER_DAY = 20
    const val WRONG_CODES = 5
    const val WRONG_CODE_WINDOW_MS = 10 * 60_000L
    const val CODE_PAUSE_MS = 10 * 60_000L
    const val ALERT_GAP_MS = 60 * 60_000L
    const val ALERTS_PER_DAY = 10

    /** The times still within a day of [now] (either side). */
    fun recent(times: List<Long>, now: Long): List<Long> = times.filter { it > now - DAY_MS && it < now + DAY_MS }

    /** A STATUS reply may go: none in the last minute and fewer than [REPLIES_PER_DAY] in the last 24 hours. */
    fun replyAllowed(sent: List<Long>, now: Long): Boolean {
        val day = recent(sent, now)
        return day.size < REPLIES_PER_DAY && day.none { now - it < REPLY_GAP_MS }
    }

    /** Codes are refused until [pausedUntil]; an end further away than one pause means the clock went back. */
    fun codesPaused(pausedUntil: Long, now: Long): Boolean = now < pausedUntil && pausedUntil - now <= CODE_PAUSE_MS

    /**
     * Records one wrong code at [now]. Returns the wrong-code times to keep and whether this one is the
     * [WRONG_CODES]th within [WRONG_CODE_WINDOW_MS] (then the list is emptied and codes pause).
     */
    fun wrongCode(times: List<Long>, now: Long): Pair<List<Long>, Boolean> {
        val window = times.filter { it in (now - WRONG_CODE_WINDOW_MS + 1)..now } + now
        return if (window.size >= WRONG_CODES) emptyList<Long>() to true else window to false
    }

    /** An alert of [kind] may be raised: none of that kind in the last hour, fewer than [ALERTS_PER_DAY] in 24 hours. */
    fun alertAllowed(raised: List<Pair<String, Long>>, kind: String, now: Long): Boolean {
        val day = raised.filter { it.second > now - DAY_MS && it.second < now + DAY_MS }
        return day.size < ALERTS_PER_DAY && day.none { it.first == kind && now - it.second < ALERT_GAP_MS }
    }
}

/** What a tamper alert is about. */
enum class TamperKind { WRONG_CODES, BAD_COMMAND_SIGNATURE }

/**
 * Tamper alerts by SMS (PLAN.md 7.8) to every parent number, through [ParentSms] only. Rate limited by
 * [SmsLimits.alertAllowed], counted when raised. Each alert is queued per number and leaves the queue once handed to the
 * radio; one the phone refuses (no SIM, no service, no permission) stays queued, and one the radio later reports as not
 * sent is put back ([onSent]). [flush] tries the queue again at each sync. The rate-limit log is never consulted again
 * for a queued alert, so a failed send cannot use up the alert: it is still sent later.
 *
 * Every read-modify-write of the queue and the log holds [LOCK]: the SMS receiver, the sent-result receiver and the
 * sync worker run on different threads. [LOCK] never takes [org.novrin.kids.sync.SyncLock], so the sync (which holds
 * SyncLock while it raises an alert) cannot deadlock with it.
 */
class TamperAlerts(
    private val settings: Settings,
    private val sms: ParentSms,
    private val now: () -> Long = System::currentTimeMillis,
    /** How the parent can tell this phone from the others, e.g. its model; "this phone" when blank. */
    private val phoneLabel: String? = null,
) {
    fun raise(kind: TamperKind) { synchronized(LOCK) {
        val t = now()
        if (!SmsLimits.alertAllowed(settings.smsAlertLog, kind.name, t)) return
        settings.smsAlertLog = settings.smsAlertLog.filter { it.second > t - SmsLimits.DAY_MS && it.second < t + SmsLimits.DAY_MS } + (kind.name to t)
        val text = text(kind)
        settings.smsAlertEntries = (settings.smsAlertEntries + settings.parentNumbers.map { QueuedAlert(it, text, t) }).takeLast(MAX_QUEUED)
        flush()
    } }

    /**
     * Hands every queued alert to the radio; keeps those the phone refused. A number no longer a parent's is dropped,
     * and so is an alert raised more than [MAX_AGE_MS] ago: after days without credit it would read as news. One sent
     * more than [LATE_MS] after it was raised carries the local time it was raised ([lateText]).
     */
    fun flush() { synchronized(LOCK) {
        val queued = settings.smsAlertEntries
        if (queued.isEmpty()) return
        val parents = settings.parentNumbers
        val t = now()
        settings.smsAlertEntries = queued.filter { a ->
            a.to in parents && !stale(a.raisedAt, t) && !sms.send(a.to, lateText(a.text, a.raisedAt, t), SmsKind.ALERT, a.raisedAt)
        }
    } }

    fun text(kind: TamperKind): String {
        val phone = phoneLabel?.let(SmsText::clean)?.trim()?.take(30)?.takeIf { it.isNotEmpty() }?.let { "phone $it" } ?: "this phone"
        return SmsText.clean(when (kind) {
            TamperKind.WRONG_CODES ->
                "Novrin: ${SmsLimits.WRONG_CODES} wrong command codes on $phone. Codes paused ${SmsLimits.CODE_PAUSE_MS / 60_000} min."
            TamperKind.BAD_COMMAND_SIGNATURE ->
                "Novrin: $phone refused a cloud command with a bad signature. Someone may be tampering."
        })
    }

    companion object {
        private const val MAX_QUEUED = 20

        /** A queued alert older than this is dropped, not sent. */
        const val MAX_AGE_MS = SmsLimits.DAY_MS

        /** An alert sent later than this after it was raised says when. */
        const val LATE_MS = 15 * 60_000L

        private val HH_MM = DateTimeFormatter.ofPattern("HH:mm")
        private val LATE_SUFFIX = Regex(" \\(at \\d\\d:\\d\\d\\)$")

        /** Older than a day; a time in the future (the clock went back) is stale too, as it cannot be trusted. */
        fun stale(raisedAt: Long, now: Long): Boolean = now - raisedAt > MAX_AGE_MS || raisedAt > now + LATE_MS

        /** [text], plus " (at 14:05)" (Lagos time) when sent more than [LATE_MS] after [raisedAt]; one SMS, GSM basic. */
        fun lateText(text: String, raisedAt: Long, now: Long): String {
            if (now - raisedAt <= LATE_MS) return text
            val at = " (at ${HH_MM.format(Instant.ofEpochMilli(raisedAt).atZone(DataDecisions.LAGOS))})"
            return SmsText.clean(text.take(SmsText.MAX - at.length)) + at
        }

        /** Guards [Settings.smsAlertQueue] and [Settings.smsAlertLog] in this process. */
        private val LOCK = Any()

        /**
         * The radio's result for an SMS handed over with [kind]. A tamper alert not sent ([ok] false) goes back in the
         * queue, once, for the next [flush]; a STATUS reply is never retried. Returns true when it was re-queued.
         */
        fun onSent(
            settings: Settings, kind: SmsKind?, to: String, text: String, ok: Boolean,
            raisedAt: Long = 0L, now: Long = System.currentTimeMillis(),
        ): Boolean = synchronized(LOCK) inner@{
            if (ok || kind != SmsKind.ALERT || to !in settings.parentNumbers) return@inner false
            // The radio was given the text with a time on it when late; queue the base text, once, with its true time.
            val base = text.replace(LATE_SUFFIX, "")
            val at = if (raisedAt > 0L) raisedAt else now
            if (stale(at, now)) return@inner false
            val queued = settings.smsAlertEntries
            if (queued.any { it.to == to && it.text == base }) return@inner false
            settings.smsAlertEntries = (queued + QueuedAlert(to, base, at)).takeLast(MAX_QUEUED)
            true
        }
    }
}
