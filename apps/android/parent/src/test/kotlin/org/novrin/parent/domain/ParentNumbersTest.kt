package org.novrin.parent.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/** The website's tests/parent-numbers.test.ts cases (SHARED_RULES 1.3), one for one. */
class ParentNumbersTest {
    @ParameterizedTest
    @CsvSource(
        "08031234567, +2348031234567",
        "2348031234567, +2348031234567",
        "'+234 803 123 4567', +2348031234567",
        "0803-123-4567, +2348031234567",
        "'(0803) 123 4567', +2348031234567",
        "'+44 7700 900123', +447700900123",
    )
    fun `accepts and normalises`(raw: String, phone: String) {
        assertEquals(ParentNumbers.Parsed.Ok(phone), ParentNumbers.parse(raw))
    }

    @ParameterizedTest
    @ValueSource(strings = ["0803ABC4567", "+234803123456x", "08031234567 ext", "O8031234567", "+2348O31234567"])
    fun `rejects a number containing a letter`(raw: String) {
        assertEquals(ParentNumbers.Parsed.Error(ParentNumbers.PHONE_ERROR), ParentNumbers.parse(raw))
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "+", "1234567", "+1234567", "+1234567890123456", "080312"])
    fun `rejects anything but + and 8 to 15 digits`(raw: String) {
        assertTrue(ParentNumbers.parse(raw) is ParentNumbers.Parsed.Error)
    }
}
