package org.novrin.kids.rules

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** `approve_install`: app_name and minutes (1-240), package optional; nothing else. Signed and checked like every kind. */
class ApproveInstallCommandTest {
    private val key = ByteArray(32) { it.toByte() }
    private val now = "2027-03-10T12:00:00Z"

    private fun verify(payload: Map<String, Any?>, expires: String = "2027-03-10T18:00:00Z"): VerifyResult {
        val c = SignedCommand("00000000-0000-4000-8000-000000000001", "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", "approve_install",
            payload + ("expires_at" to expires), "")
        return Commands.verify(key, c.copy(signature = Commands.sign(key, c)), now)
    }

    @Test
    fun `a signed approval with a name and minutes, with or without a package, is accepted`() {
        assertEquals(VerifyResult.OK, verify(mapOf("app_name" to "Duolingo", "minutes" to 60)))
        assertEquals(VerifyResult.OK, verify(mapOf("app_name" to "Duolingo", "minutes" to 60, "package" to "com.duolingo")))
    }

    @Test
    fun `minutes outside 1 to 240 are refused`() {
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("app_name" to "Duolingo", "minutes" to 0)))
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("app_name" to "Duolingo", "minutes" to 241)))
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("app_name" to "Duolingo", "minutes" to "60")))
    }

    @Test
    fun `a missing, blank, long or control-character name is refused`() {
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("minutes" to 60)))
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("app_name" to "  ", "minutes" to 60)))
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("app_name" to "a".repeat(101), "minutes" to 60)))
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("app_name" to "Duo\nlingo", "minutes" to 60)))
    }

    @Test
    fun `a bad package or an extra key is refused`() {
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("app_name" to "Duolingo", "minutes" to 60, "package" to "duolingo")))
        assertEquals(VerifyResult.BAD_PAYLOAD, verify(mapOf("app_name" to "Duolingo", "minutes" to 60, "installs" to "all")))
    }

    @Test
    fun `an expired or tampered approval is refused`() {
        assertEquals(VerifyResult.EXPIRED, verify(mapOf("app_name" to "Duolingo", "minutes" to 60), expires = now))
        val c = SignedCommand("00000000-0000-4000-8000-000000000001", "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", "approve_install",
            mapOf("app_name" to "Duolingo", "minutes" to 60, "expires_at" to "2027-03-10T18:00:00Z"), "")
        val signed = c.copy(signature = Commands.sign(key, c))
        // The child cannot swap the app or stretch the window: any change breaks the signature.
        assertEquals(VerifyResult.BAD_SIGNATURE, Commands.verify(key, signed.copy(payload = signed.payload + ("minutes" to 240)), now))
        assertEquals(VerifyResult.BAD_SIGNATURE, Commands.verify(key, signed.copy(payload = signed.payload + ("app_name" to "TikTok")), now))
    }
}
