package org.aevora.kids.rules

import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** SHARED_RULES.md section 1.1 and 1.2: HOTP (RFC 4226) and TOTP (RFC 6238), HMAC-SHA1, 6 digits. */
object Codes {
    const val DIGITS = 6

    /** Look-ahead window for SMS command codes: last_used + 1 .. last_used + 20. */
    const val HOTP_WINDOW = 20

    const val TOTP_STEP_SECONDS = 30L

    fun hotp(secret: ByteArray, counter: Long, digits: Int = DIGITS): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(secret, "HmacSHA1"))
        val h = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array())
        val off = h[h.size - 1].toInt() and 0x0f
        val bin = ((h[off].toInt() and 0x7f) shl 24) or
            ((h[off + 1].toInt() and 0xff) shl 16) or
            ((h[off + 2].toInt() and 0xff) shl 8) or
            (h[off + 3].toInt() and 0xff)
        var mod = 1
        repeat(digits) { mod *= 10 }
        return (bin % mod).toString().padStart(digits, '0')
    }

    fun totp(secret: ByteArray, unixSeconds: Long, digits: Int = DIGITS): String =
        hotp(secret, Math.floorDiv(unixSeconds, TOTP_STEP_SECONDS), digits)

    /**
     * Returns the counter that matched (the new last_used) if [code] equals HOTP(secret, c) for some
     * c in lastUsed+1 .. lastUsed+[window], or null. A code at or below lastUsed is never accepted.
     */
    fun acceptHotp(secret: ByteArray, lastUsed: Long, code: String, window: Int = HOTP_WINDOW): Long? {
        for (c in lastUsed + 1..lastUsed + window) {
            if (sameCode(hotp(secret, c), code)) return c
        }
        return null
    }

    /** Accepts the code for the current 30-second step and one step either side. */
    fun acceptTotp(secret: ByteArray, unixSeconds: Long, code: String): Boolean {
        val t = Math.floorDiv(unixSeconds, TOTP_STEP_SECONDS)
        return (t - 1..t + 1).any { s -> s >= 0 && sameCode(hotp(secret, s), code) }
    }

    private fun sameCode(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.US_ASCII), b.toByteArray(Charsets.US_ASCII))
}
