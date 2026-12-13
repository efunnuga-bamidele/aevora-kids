package org.aevora.kids.admin

import org.aevora.kids.store.Settings
import org.aevora.kids.testing.MemoryStore
import org.aevora.kids.testing.UnreadableStore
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
    fun `importing twice keeps the first secret, numbers and last-used counter`() {
        val first = mapOf(
            Enrolment.PARENT_NUMBERS to "+2348031234567",
            Enrolment.HOTP_SECRET_HEX to "3132333435363738393031323334353637383930",
            Enrolment.TOTP_SECRET_HEX to "3132333435363738393031323334353637383930",
        )
        Enrolment.import(first::get, settings)
        settings.hotpLastUsed = 7

        val second = mapOf(
            Enrolment.PARENT_NUMBERS to "+2348099999999",
            Enrolment.HOTP_SECRET_HEX to "6161616161616161616161616161616161616161",
            Enrolment.TOTP_SECRET_HEX to "6161616161616161616161616161616161616161",
        )
        assertEquals(emptySet<String>(), Enrolment.import(second::get, settings))

        assertArrayEquals("12345678901234567890".toByteArray(), settings.hotpSecret)
        assertEquals(7L, settings.hotpLastUsed)
        assertEquals(setOf("+2348031234567"), settings.parentNumbers)
        assertArrayEquals("12345678901234567890".toByteArray(), settings.totpSecret)
    }

    @Test
    fun `parent numbers that are not phone numbers are rejected`() {
        val extras = mapOf(Enrolment.PARENT_NUMBERS to "Mum, -, +, MTN, 0803 123 4567, +1234")
        assertEquals(setOf(Enrolment.PARENT_NUMBERS), Enrolment.import(extras::get, settings))
        assertEquals(setOf("+2348031234567"), settings.parentNumbers)
    }

    @Test
    fun `a list with no real phone number imports nothing`() {
        val extras = mapOf(Enrolment.PARENT_NUMBERS to "Mum,-,+")
        assertEquals(emptySet<String>(), Enrolment.import(extras::get, settings))
        assertEquals(emptySet<String>(), settings.parentNumbers)
    }

    @Test
    fun `nothing is imported when the store cannot be read`() {
        val extras = mapOf(
            Enrolment.PARENT_NUMBERS to "+2348031234567",
            Enrolment.HOTP_SECRET_HEX to "3132333435363738393031323334353637383930",
        )
        assertEquals(emptySet<String>(), Enrolment.import(extras::get, Settings(UnreadableStore())))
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
