package org.novrin.kids.setup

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
