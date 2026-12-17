package org.novrin.kids.admin

import org.novrin.kids.store.Settings
import org.novrin.kids.testing.MemoryStore
import org.novrin.kids.testing.UnreadableStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EnrolmentTest {
    private val store = MemoryStore()
    private val settings = Settings(store)

    @Test
    fun `keeps the setup code from the admin extras, spaces removed`() {
        assertTrue(Enrolment.import(mapOf(Enrolment.ENROL_CODE to "1234 5678")::get, settings))
        assertEquals("12345678", settings.pendingEnrolCode)
    }

    @Test
    fun `keeps a setup code written with a dash`() {
        assertTrue(Enrolment.import(mapOf(Enrolment.ENROL_CODE to "1234-5678")::get, settings))
        assertEquals("12345678", settings.pendingEnrolCode)
    }

    @Test
    fun `secrets and parent numbers in the extras are never read`() {
        val extras = mapOf(
            "novrin.parent_numbers" to "+2348031234567",
            "novrin.hotp_secret_hex" to "3132333435363738393031323334353637383930",
            "novrin.totp_secret_hex" to "3132333435363738393031323334353637383930",
        )
        assertFalse(Enrolment.import(extras::get, settings))
        assertNull(settings.hotpSecret)
        assertEquals(emptySet<String>(), settings.parentNumbers)
        assertEquals(emptyMap<String, String>(), store.map)
    }

    @Test
    fun `first enrolment wins - an enrolled phone ignores a new code`() {
        settings.hotpSecret = "12345678901234567890".toByteArray()
        assertFalse(Enrolment.import(mapOf(Enrolment.ENROL_CODE to "12345678")::get, settings))
        assertNull(settings.pendingEnrolCode)
    }

    @Test
    fun `nothing is kept when the store cannot be read`() {
        assertFalse(Enrolment.import(mapOf(Enrolment.ENROL_CODE to "12345678")::get, Settings(UnreadableStore())))
    }

    @Test
    fun `malformed codes are skipped`() {
        for (bad in listOf("1234567", "123456789", "1234abcd", "")) {
            assertFalse(Enrolment.import(mapOf(Enrolment.ENROL_CODE to bad)::get, settings), bad)
        }
        assertNull(settings.pendingEnrolCode)
    }
}
