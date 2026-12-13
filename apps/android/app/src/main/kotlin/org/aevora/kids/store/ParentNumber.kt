package org.aevora.kids.store

import org.aevora.kids.rules.Phone

/**
 * Parent numbers and SMS senders in E.164 form. [Phone.normalise] turns letters and junk ("Mum", "-",
 * an alphanumeric sender ID like "MTN") into a bare "+" or a short digit run, so anything that is not
 * `+` and 8 to 15 digits, or that contains letters, is not a phone number.
 */
object ParentNumber {
    private val E164 = Regex("^\\+\\d{8,15}$")
    private val LETTER = Regex("\\p{L}")

    /** The normalised number, or null if [raw] is not a phone number. */
    fun normaliseOrNull(raw: String): String? {
        if (LETTER.containsMatchIn(raw)) return null
        return Phone.normalise(raw).takeIf(E164::matches)
    }
}
