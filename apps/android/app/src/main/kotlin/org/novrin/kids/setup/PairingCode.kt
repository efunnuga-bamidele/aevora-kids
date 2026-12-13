package org.novrin.kids.setup

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Exactly the 6 numbers Wireless debugging shows: nothing else, not even a space. */
private val PAIRING_CODE = Regex("^[0-9]{6}$")

/** [text] when it is a pairing code, else null. */
fun validPairingCode(text: CharSequence?): String? = text?.toString()?.takeIf { PAIRING_CODE.matches(it) }

/** What the pairing notification says after a reply, and whether pairing is done (the code box can go). */
data class PairReply(val text: String, val paired: Boolean)

const val PAIRED_IN_NOTIFICATION = "Paired. Go back to Novrin."
const val NOT_A_PAIRING_CODE = "Type only the 6 numbers from the pairing screen."

/**
 * Handles a code typed in the pairing notification: anything but 6 numbers is turned away without calling [pair];
 * otherwise [pair] runs and its message becomes the notification's text.
 */
suspend fun replyToPairingCode(raw: CharSequence?, pair: suspend (String) -> Checklist): PairReply {
    val code = validPairingCode(raw) ?: return PairReply(NOT_A_PAIRING_CODE, paired = false)
    val message = pair(code).message
    return if (message?.ok == true) PairReply(PAIRED_IN_NOTIFICATION, paired = true)
    else PairReply(message?.text ?: NOT_A_PAIRING_CODE, paired = false)
}

const val TYPE_THE_CODE = "Type the pairing code here"
const val CHECKING_THE_CODE = "Checking the code..."

/** What the pairing notification shows: [text], the code box or not, and whether tapping it opens Novrin. */
data class PairingNotice(val text: String, val codeBox: Boolean, val opensNovrin: Boolean = false)

/** Where [PairingCodeBox] shows its notice: the notification shade on a phone, a list in tests. */
interface PairingNoticeShade {
    fun show(notice: PairingNotice)
    fun remove()
}

/**
 * The pairing-code box, one per process and tied to no screen: a code typed in the shade is paired even after the
 * screen that offered the box is gone, or the process was killed and started again for the reply. The reply is
 * checked at once ([receive], a broadcast); the pairing runs later ([pairWaiting], a background job). The code
 * waits only in memory, is never logged, and anything but 6 numbers never reaches [pair].
 */
class PairingCodeBox(private val shade: PairingNoticeShade, private val pair: suspend (String) -> Checklist) {
    private val waiting = AtomicReference<String?>(null)
    private val removals = AtomicInteger()
    @Volatile
    private var paired = false

    fun offer() {
        paired = false
        shade.show(PairingNotice(TYPE_THE_CODE, codeBox = true))
    }

    /** A reply typed in the box. True when it is a code waiting for [pairWaiting]; anything else is turned away here. */
    fun receive(raw: CharSequence?): Boolean {
        val code = validPairingCode(raw)
        if (code == null) {
            shade.show(PairingNotice(NOT_A_PAIRING_CODE, codeBox = true))
            return false
        }
        waiting.set(code)
        // Until the notification is posted again the shade shows a spinner; the box goes while the code is checked.
        shade.show(PairingNotice(CHECKING_THE_CODE, codeBox = false))
        return true
    }

    /** Pairs the code [receive] accepted and shows the result. No code (lost with the process): the box comes back. */
    suspend fun pairWaiting() {
        val removed = removals.get()
        val code = waiting.getAndSet(null) ?: return offer()
        val reply = replyToPairingCode(code, pair)
        if (removals.get() != removed) return // removed meanwhile
        paired = reply.paired
        shade.show(PairingNotice(reply.text, codeBox = !reply.paired, opensNovrin = reply.paired))
    }

    /** Back in Novrin after pairing: the "Paired" notice has done its job. */
    fun dismissIfPaired() {
        if (paired) remove()
    }

    fun remove() {
        removals.incrementAndGet()
        waiting.set(null)
        paired = false
        shade.remove()
    }
}
