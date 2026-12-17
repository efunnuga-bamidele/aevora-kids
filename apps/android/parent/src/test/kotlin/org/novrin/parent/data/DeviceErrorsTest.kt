package org.novrin.parent.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DeviceErrorsTest {
    private val fallback = "Could not create a code. Please try again."

    @Test fun `the enrolment functions' refusals become plain words that say what to do`() {
        assertEquals(
            "This device is already linked, or was removed. Refresh the list.",
            DeviceErrors.plain(400, "P0001", "device not found or already enrolled", fallback),
        )
        assertEquals("This child is not on your account. Sign out and in again.", DeviceErrors.plain(400, "P0001", "not your child", fallback))
        assertEquals("This device is no longer on your account. Refresh the list.", DeviceErrors.plain(400, "P0001", "device not found", fallback))
        assertEquals("Choose Android or Windows.", DeviceErrors.plain(400, "P0001", "platform must be android or windows", fallback))
        assertEquals("Your account is not allowed to do that. Sign out and in again.", DeviceErrors.plain(403, "42501", "new row violates row-level security policy", fallback))
    }

    @Test fun `raw server text is never shown`() {
        assertEquals(fallback, DeviceErrors.plain(400, "P0001", "something else went wrong", fallback))
        assertEquals(fallback, DeviceErrors.plain(500, null, "internal error at line 3", fallback))
        assertEquals(fallback, DeviceErrors.plain(400, "22P02", "not your child", fallback))
        assertEquals(fallback, DeviceErrors.plain(HttpException(409, "23505"), fallback))
    }
}
