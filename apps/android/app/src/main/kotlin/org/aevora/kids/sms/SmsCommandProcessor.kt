package org.aevora.kids.sms

import org.aevora.kids.policy.DeviceActions
import org.aevora.kids.rules.Codes
import org.aevora.kids.rules.ParseStatus
import org.aevora.kids.rules.SmsCommand
import org.aevora.kids.rules.SmsParser
import org.aevora.kids.store.ParentNumber
import org.aevora.kids.store.Settings
import org.aevora.kids.store.StoreUnreadableException

/** SHARED_RULES.md 1.1 and 1.3, PLAN.md 7.8. Never replies to anyone in this slice. */
class SmsCommandProcessor(
    private val settings: Settings,
    private val actions: DeviceActions,
    private val now: () -> Long = System::currentTimeMillis,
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

        val secret = settings.hotpSecret
        val counter = secret?.let { Codes.acceptHotp(it, settings.hotpLastUsed, parsed.code!!) }
        if (counter == null) {
            // TODO(slice: tamper alerts): repeated wrong codes should alert the parent.
            settings.rejectedSmsCodes = settings.rejectedSmsCodes + 1
            return Outcome.RejectedCode
        }
        // Persist before acting, so the code cannot be replayed even if the command fails part-way.
        settings.hotpLastUsed = counter

        when (command) {
            SmsCommand.LOCK -> actions.lock()
            SmsCommand.UNLOCK -> actions.unlock()
            SmsCommand.BEDTIME -> actions.startBedtime()
            // TODO(slice: learn-to-earn ledger): BONUS adds a reward_ledger entry.
            // TODO(slice: VPN data firewall): DATA +N / ON / OFF feeds the data decision.
            // TODO(slice: SMS status reply): STATUS texts a short status back to this parent number only.
            SmsCommand.BONUS, SmsCommand.DATA, SmsCommand.STATUS ->
                settings.recordPending(now(), command.name, parsed.argument)
        }
        return Outcome.Executed(command, parsed.argument)
    }
}
