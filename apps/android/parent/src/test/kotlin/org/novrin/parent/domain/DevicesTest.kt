package org.novrin.parent.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.parent.domain.Devices.Health
import org.novrin.parent.domain.Devices.Tone
import java.time.Instant

/** The website's tests/device-health.test.ts, protection-note.test.ts and relativeTime cases, ported. */
class DevicesTest {
    private val now = Instant.parse("2026-12-13T12:00:00Z").toEpochMilli()
    private fun ago(h: Double) = Instant.ofEpochMilli(now - (h * 3_600_000).toLong()).toString()
    private fun health(status: String, seen: String?, released: Boolean = false) = Devices.health(status, seen, released, now)

    @Test fun `ok for an active device seen in the last day`() {
        assertEquals(Health(Tone.OK, "Active"), health("active", ago(0.1)))
        assertEquals(Tone.OK, health("active", ago(23.0)).tone)
    }

    @Test fun `warns when an active device has not been seen for a day or more, or never`() {
        assertEquals(Health(Tone.WARN, "Not seen recently"), health("active", ago(25.0)))
        assertEquals(Health(Tone.WARN, "Not connected yet"), health("active", null))
    }

    @Test fun `set-up, lost and retired devices show their status`() {
        assertEquals(Health(Tone.WARN, "Waiting to be set up"), health("pending", null))
        assertEquals(Health(Tone.DANGER, "Lost"), health("lost", ago(1.0)))
        assertEquals(Health(Tone.MUTED, "Retired"), health("retired", ago(1.0)))
    }

    @Test fun `released phones show Removed, retired ones still Retired`() {
        assertEquals(Health(Tone.MUTED, "Removed"), health("active", ago(0.1), released = true))
        assertEquals("Removed", health("lost", ago(0.1), released = true).label)
        assertEquals("Retired", health("retired", null, released = true).label)
    }

    @Test fun `protection notes`() {
        assertTrue(Devices.protectionNote("active", true, false)!!.let { it.ok && it.text.startsWith("Protected") })
        val bad = Devices.protectionNote("active", false, false)!!
        assertTrue(!bad.ok && bad.text.contains("factory reset"))
        assertNull(Devices.protectionNote("active", null, false))
        assertNull(Devices.protectionNote("retired", false, false))
        assertNull(Devices.protectionNote("pending", false, false))
        assertEquals(false, Devices.protectionNote("lost", false, false)?.ok)
        assertNull(Devices.protectionNote("active", true, true))
    }

    @Test fun `relative time`() {
        val t = Instant.parse("2027-03-10T12:00:00Z").toEpochMilli()
        assertEquals("never", Devices.relativeTime(null, t))
        assertEquals("just now", Devices.relativeTime("2027-03-10T11:59:30Z", t))
        assertEquals("5 min ago", Devices.relativeTime("2027-03-10T11:55:00Z", t))
        assertEquals("3 h ago", Devices.relativeTime("2027-03-10T09:00:00Z", t))
        assertEquals("1 day ago", Devices.relativeTime("2027-03-09T11:00:00Z", t))
        assertEquals("3 days ago", Devices.relativeTime("2027-03-07T12:00:00Z", t))
    }
}
