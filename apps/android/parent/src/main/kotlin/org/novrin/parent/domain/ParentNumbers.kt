package org.novrin.parent.domain

import org.novrin.kids.rules.Phone

/** Ported from the website's lib/parent-numbers.ts and the Settings page's notices (lib/notices.ts); keep them in step. */
object ParentNumbers {
    val PHONE_RE = Regex("^\\+\\d{8,15}$")
    private val LETTER = Regex("\\p{L}")

    const val PHONE_ERROR = "Enter a phone number, e.g. 0803 123 4567 or +234 803 123 4567."
    const val DUPLICATE = "That number is already on the list."
    const val ADD_FAILED = "Could not add the number. Please try again."
    const val SAVED = "Saved."
    const val SAVED_OFFLINE = "Saved. Devices will pick up the change at their next check-in."
    const val REMOVED = "Removed."
    const val REMOVED_OFFLINE = "Removed. Devices will pick up the change at their next check-in."
    const val ERROR = "Something went wrong. Nothing was changed; please try again."

    sealed interface Parsed {
        data class Ok(val phone: String) : Parsed
        data class Error(val message: String) : Parsed
    }

    /** SHARED_RULES 1.3: normalises to E.164 Nigerian form, then checks it: no letters, and `+` then 8 to 15 digits. */
    fun parse(raw: String): Parsed {
        if (LETTER.containsMatchIn(raw)) return Parsed.Error(PHONE_ERROR)
        val phone = Phone.normalise(raw.trim())
        return if (PHONE_RE.matches(phone)) Parsed.Ok(phone) else Parsed.Error(PHONE_ERROR)
    }
}
