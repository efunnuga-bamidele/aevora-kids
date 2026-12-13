package org.aevora.kids.ui

import org.aevora.kids.policy.Protection
import org.aevora.kids.store.EnrolmentState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class StatusScreenLogicTest {
    private val allGood = Status(
        deviceOwner = true,
        uninstallBlocked = true,
        protections = Protection.entries.map { it to true },
        enrolment = EnrolmentState.ENROLLED,
        parentNumbers = 2,
        parentNumbersMissing = false,
        smsPermission = true,
        locked = false,
        bedtime = false,
    )

    @Test
    fun `an enrolled Device Owner phone with nothing on is all good`() {
        assertEquals(Mood.ALL_GOOD, moodOf(allGood))
    }

    @Test
    fun `the most urgent state wins`() {
        val everything = allGood.copy(
            enrolment = EnrolmentState.STORE_UNREADABLE, locked = true, bedtime = true, deviceOwner = false,
        )
        assertEquals(Mood.PROBLEM, moodOf(everything))
        assertEquals(Mood.LOCKED, moodOf(everything.copy(enrolment = EnrolmentState.NOT_ENROLLED)))
        assertEquals(Mood.BEDTIME, moodOf(everything.copy(enrolment = EnrolmentState.NOT_ENROLLED, locked = false)))
        assertEquals(Mood.SET_UP, moodOf(everything.copy(enrolment = EnrolmentState.NOT_ENROLLED, locked = false, bedtime = false)))
        assertEquals(Mood.NOT_PROTECTED, moodOf(allGood.copy(deviceOwner = false)))
    }

    @Test
    fun `the setup code keeps only ASCII digits, at most eight`() {
        assertEquals("12345678", cleanSetupCode("1234 5678"))
        assertEquals("12345678", cleanSetupCode("12-34.56,789"))
        assertEquals("", cleanSetupCode("abc"))
        // Arabic-Indic digits are digits to Char.isDigit but not to the server's [0-9]{8}.
        assertEquals("12", cleanSetupCode("1١2"))
    }
}
