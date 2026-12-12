package org.aevora.kids.admin

import org.aevora.kids.store.Settings
import org.aevora.kids.testing.MemoryStore
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class EnrolmentTest {
    private val settings = Settings(MemoryStore())

    @Test
    fun `imports normalised parent numbers and hex secrets`() {
        val extras = mapOf(
            Enrolment.PARENT_NUMBERS to "0803 123 4567, +44 7700 900123",
            Enrolment.HOTP_SECRET_HEX to "3132333435363738393031323334353637383930",
            Enrolment.TOTP_SECRET_HEX to "\\x3132333435363738393031323334353637383930",
        )
        val done = Enrolment.import(extras::get, settings)

        assertEquals(extras.keys, done)
        assertEquals(setOf("+2348031234567", "+447700900123"), settings.parentNumbers)
        assertArrayEquals("12345678901234567890".toByteArray(), settings.hotpSecret)
        assertArrayEquals("12345678901234567890".toByteArray(), settings.totpSecret)
    }

    @Test
    fun `malformed or wrong-length secrets are skipped`() {
        val extras = mapOf(
            Enrolment.HOTP_SECRET_HEX to "zz32333435363738393031323334353637383930",
            Enrolment.TOTP_SECRET_HEX to "3132",
        )
        assertEquals(emptySet<String>(), Enrolment.import(extras::get, settings))
        assertNull(settings.hotpSecret)
        assertNull(settings.totpSecret)
    }
}
