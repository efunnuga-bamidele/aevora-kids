package org.aevora.kids.admin

import org.aevora.kids.store.EnrolmentState
import org.aevora.kids.store.Hex
import org.aevora.kids.store.ParentNumber
import org.aevora.kids.store.Settings

/**
 * First-run settings carried in the QR code's admin extras bundle
 * (`android.app.extra.PROVISIONING_ADMIN_EXTRAS_BUNDLE`, see docs/ANDROID_PROVISIONING.md).
 * TODO(slice: Supabase sync): refresh parent numbers and secrets from `parent_number` / `device_secret`.
 */
object Enrolment {
    const val PARENT_NUMBERS = "aevora.parent_numbers"
    const val HOTP_SECRET_HEX = "aevora.hotp_secret_hex"
    const val TOTP_SECRET_HEX = "aevora.totp_secret_hex"
    const val SECRET_BYTES = 20

    /**
     * Imports whatever valid values [extra] provides; malformed values (including parent numbers that are
     * not `+` and 8 to 15 digits) are skipped. Returns the keys imported.
     *
     * First enrolment wins: once a HOTP secret is stored, or if the store cannot be read, nothing is
     * imported, so nobody can swap in their own numbers and secret. Re-enrolment needs a factory reset.
     */
    fun import(extra: (String) -> String?, settings: Settings): Set<String> {
        if (settings.enrolmentState != EnrolmentState.NOT_ENROLLED) return emptySet()
        val done = mutableSetOf<String>()
        extra(PARENT_NUMBERS)?.split(',')?.mapNotNull(ParentNumber::normaliseOrNull)?.let { numbers ->
            if (numbers.isNotEmpty()) {
                settings.parentNumbers = numbers.toSet()
                done += PARENT_NUMBERS
            }
        }
        secret(extra(HOTP_SECRET_HEX))?.let {
            settings.hotpSecret = it
            settings.hotpLastUsed = 0
            done += HOTP_SECRET_HEX
        }
        secret(extra(TOTP_SECRET_HEX))?.let {
            settings.totpSecret = it
            done += TOTP_SECRET_HEX
        }
        return done
    }

    private fun secret(hex: String?): ByteArray? =
        hex?.let(Hex::decodeOrNull)?.takeIf { it.size == SECRET_BYTES }
}
