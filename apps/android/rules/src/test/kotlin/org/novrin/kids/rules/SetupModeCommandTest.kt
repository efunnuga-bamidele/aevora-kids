package org.novrin.kids.rules

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The `setup_mode` command: payload exactly `minutes` (an integer 0..240) and `expires_at`. */
class SetupModeCommandTest {
    private val key = ByteArray(32) { it.toByte() }
    private val now = "2027-03-10T12:00:00Z"

    private fun verify(payload: Map<String, Any?>): VerifyResult {
        val c = SignedCommand("00000000-0000-4000-8000-000000000001", "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", "setup_mode",
            payload + ("expires_at" to "2027-03-10T18:00:00Z"), "")
        val signed = try { c.copy(signature = Commands.sign(key, c)) } catch (e: IllegalArgumentException) { c.copy(signature = "00") }
        return Commands.verify(key, signed, now)
    }

    @Test
    fun `0 and 240 minutes are accepted`() {
        assertEquals(VerifyResult.OK, verify(mapOf("minutes" to 0)))
        assertEquals(VerifyResult.OK, verify(mapOf("minutes" to 240L)))
    }

    @Test
    fun `a missing, out of range, fractional or extra value is bad_payload`() {
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(emptyMap()))
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("minutes" to 241)))
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("minutes" to -1)))
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("minutes" to "30")))
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("minutes" to 30, "on" to true)))
    }

    @Test
    fun `a fractional value cannot even be signed, so it is bad_payload`() {
        val c = SignedCommand("00000000-0000-4000-8000-000000000001", "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", "setup_mode",
            mapOf("minutes" to 1.5, "expires_at" to "2027-03-10T18:00:00Z"), "ab")
        assertEquals(VerifyResult.BAD_PAYLOAD, Commands.verify(key, c, now))
    }
}
