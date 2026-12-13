package org.novrin.kids.rules

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The `release` command: payload exactly `expires_at`, signed and checked like every other kind. */
class ReleaseCommandTest {
    private val key = ByteArray(32) { it.toByte() }
    private val now = "2027-03-10T12:00:00Z"

    private fun verify(payload: Map<String, Any?>, expires: String = "2027-03-10T18:00:00Z"): VerifyResult {
        val c = SignedCommand("00000000-0000-4000-8000-000000000001", "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", "release",
            payload + ("expires_at" to expires), "")
        return Commands.verify(key, c.copy(signature = Commands.sign(key, c)), now)
    }

    @Test
    fun `release with only expires_at is accepted`() {
        assertEquals(VerifyResult.OK, verify(emptyMap()))
    }

    @Test
    fun `any extra key is bad_payload`() {
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("minutes" to 5)))
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("confirm" to true)))
    }

    @Test
    fun `an expired release is refused`() {
        assertEquals(VerifyResult.EXPIRED, verify(emptyMap(), expires = now))
    }

    @Test
    fun `a release signed with another key is refused`() {
        val c = SignedCommand("00000000-0000-4000-8000-000000000001", "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", "release",
            mapOf("expires_at" to "2027-03-10T18:00:00Z"), "")
        val forged = c.copy(signature = Commands.sign(ByteArray(32) { 7 }, c))
        assertEquals(VerifyResult.BAD_SIGNATURE, Commands.verify(key, forged, now))
    }
}
