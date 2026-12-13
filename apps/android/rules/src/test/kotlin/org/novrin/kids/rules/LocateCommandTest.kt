package org.novrin.kids.rules

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The `locate` command: payload exactly `expires_at`, signed and checked like every other kind. */
class LocateCommandTest {
    private val key = ByteArray(32) { it.toByte() }
    private val now = "2027-03-10T12:00:00Z"

    private fun verify(kind: String, payload: Map<String, Any?> = emptyMap()): VerifyResult {
        val c = SignedCommand("00000000-0000-4000-8000-000000000001", "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", kind,
            payload + ("expires_at" to "2027-03-10T18:00:00Z"), "")
        return Commands.verify(key, c.copy(signature = Commands.sign(key, c)), now)
    }

    @Test
    fun `a signed locate with only expires_at is accepted`() {
        assertEquals(VerifyResult.OK, verify("locate"))
    }

    @Test
    fun `a locate with an extra key is bad_payload`() {
        assertEquals(VerifyResult.BAD_PAYLOAD, verify("locate", mapOf("precise" to true)))
    }

    @Test
    fun `an unknown kind is still refused`() {
        assertEquals(VerifyResult.UNKNOWN_KIND, verify("locate_all"))
        assertEquals(VerifyResult.UNKNOWN_KIND, verify("wipe"))
    }
}
