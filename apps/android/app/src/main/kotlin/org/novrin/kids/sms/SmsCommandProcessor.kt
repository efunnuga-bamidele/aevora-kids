package org.novrin.kids.sms

import org.novrin.kids.data.DataDecisions
import org.novrin.kids.policy.DeviceActions
import org.novrin.kids.rules.Codes
import org.novrin.kids.rules.ParseStatus
import org.novrin.kids.rules.SmsCommand
import org.novrin.kids.rules.SmsParser
import org.novrin.kids.store.ParentNumber
import org.novrin.kids.store.Settings
import org.novrin.kids.store.StoreUnreadableException

/**
 * SHARED_RULES.md 1.1 and 1.3, PLAN.md 7.8. Texts only through [sms], which sends to parent numbers alone: a STATUS
 * reply to the verified sender, and a tamper alert after [SmsLimits.WRONG_CODES] wrong codes.
 */
class SmsCommandProcessor(
    private val settings: Settings,
    private val actions: DeviceActions,
    private val now: () -> Long = System::currentTimeMillis,
    private val sms: ParentSms? = null,
    /** What the phone knows now, for a STATUS reply; null sends none. */
    private val status: () -> StatusSnapshot? = { null },
    private val alerts: TamperAlerts? = null,
) {
    sealed interface Outcome {
        /** Sender is not a parent number (or not a phone number at all): nothing is parsed, stored or sent. */
        data object IgnoredNotParent : Outcome

        /** The encrypted settings cannot be read, so no sender can be trusted: every SMS is ignored. */
        data object IgnoredStoreUnreadable : Outcome

        /** A parent's SMS that is not a valid command. */
        data class IgnoredNotCommand(val status: ParseStatus) : Outcome

        /** Wrong, reused or out-of-window code, or no secret enrolled. */
        data object RejectedCode : Outcome

        /** After too many wrong codes every code is refused for a while, a right one too (nothing is counted). */
        data object RejectedCodesPaused : Outcome

        data class Executed(val command: SmsCommand, val argument: String?) : Outcome
    }

    fun process(sender: String, body: String): Outcome = try {
        processReadable(sender, body)
    } catch (e: StoreUnreadableException) {
        Outcome.IgnoredStoreUnreadable
    }

    private fun processReadable(sender: String, body: String): Outcome {
        val from = ParentNumber.normaliseOrNull(sender) ?: return Outcome.IgnoredNotParent
        if (from !in settings.parentNumbers) return Outcome.IgnoredNotParent

        val parsed = SmsParser.parse(body)
        if (parsed.status != ParseStatus.OK) return Outcome.IgnoredNotCommand(parsed.status)
        val command = parsed.command!!

        val t = now()
        if (SmsLimits.codesPaused(settings.codesPausedUntil, t)) return Outcome.RejectedCodesPaused
        val secret = settings.hotpSecret
        val counter = secret?.let { Codes.acceptHotp(it, settings.hotpLastUsed, parsed.code!!) }
        if (counter == null) {
            settings.rejectedSmsCodes = settings.rejectedSmsCodes + 1
            val (kept, pause) = SmsLimits.wrongCode(settings.wrongCodeTimes, t)
            settings.wrongCodeTimes = kept
            if (pause) {
                settings.codesPausedUntil = t + SmsLimits.CODE_PAUSE_MS
                alerts?.raise(TamperKind.WRONG_CODES)
            }
            return Outcome.RejectedCode
        }
        // Persist before acting, so the code cannot be replayed even if the command fails part-way.
        settings.hotpLastUsed = counter

        when (command) {
            SmsCommand.LOCK -> actions.lock()
            SmsCommand.UNLOCK -> actions.unlock()
            SmsCommand.BEDTIME -> actions.startBedtime()
            // Parsed: ON, OFF or +N with N 1..2048 (today's bonus, Africa/Lagos).
            SmsCommand.DATA -> when (val a = parsed.argument!!) {
                "ON" -> settings.dataOff = false
                "OFF" -> settings.dataOff = true
                else -> settings.addDataBonus(DataDecisions.lagosDate(now()), a.removePrefix("+").toLong())
            }
            // Parsed: N 1..240, today's fun bonus (Africa/Lagos).
            SmsCommand.BONUS -> actions.addBonus(parsed.argument!!.toInt())
            // Only to this verified parent number, at most once a minute and 20 times a day.
            // The limit is checked first, so a refused reply never pays for reading the phone's state.
            SmsCommand.STATUS -> if (sms != null && SmsLimits.replyAllowed(settings.smsReplyTimes, t)) {
                val snapshot = status()
                if (snapshot != null) {
                    settings.smsReplyTimes = SmsLimits.recent(settings.smsReplyTimes, t) + t
                    // Not retried if the radio fails to send it: the parent can ask again.
                    sms.send(from, StatusText.build(snapshot), SmsKind.STATUS)
                }
            }
        }
        return Outcome.Executed(command, parsed.argument)
    }
}
