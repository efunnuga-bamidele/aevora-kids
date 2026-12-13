package org.aevora.kids.store

import org.aevora.kids.policy.Protection
import org.aevora.kids.testing.MemoryStore
import org.aevora.kids.testing.UnreadableStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsTest {
    @Test
    fun `enrolment state follows the HOTP secret`() {
        val settings = Settings(MemoryStore())
        assertEquals(EnrolmentState.NOT_ENROLLED, settings.enrolmentState)
        settings.hotpSecret = ByteArray(20)
        assertEquals(EnrolmentState.ENROLLED, settings.enrolmentState)
    }

    @Test
    fun `an unreadable store is reported, not thrown, and keeps every protection on`() {
        val settings = Settings(UnreadableStore())
        assertEquals(EnrolmentState.STORE_UNREADABLE, settings.enrolmentState)
        assertTrue(Protection.entries.all { settings.isEnabled(it) })
    }

    @Test
    fun `parent numbers must be plus and 8 to 15 digits`() {
        val n = ParentNumber::normaliseOrNull
        assertEquals("+2348031234567", n("0803 123 4567"))
        assertEquals("+447700900123", n("+44 7700 900123"))
        assertEquals("+12345678", n("+12345678"))
        assertEquals("+123456789012345", n("+123456789012345"))
        for (bad in listOf("Mum", "-", "+", "", "MTN", "+1234567", "+1234567890123456", "Bank2348031234567")) {
            assertNull(n(bad), bad)
        }
    }
}
