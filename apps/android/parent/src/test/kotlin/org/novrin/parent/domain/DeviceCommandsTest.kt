package org.novrin.parent.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.novrin.parent.domain.DeviceCommands.Built
import org.novrin.parent.domain.DeviceCommands.Sms
import java.time.Instant

/** Mirrors the website's tests for lib/commands.ts buildPayload and lib/devices.ts. */
class DeviceCommandsTest {
    private val now = Instant.parse("2027-03-09T18:00:00.123Z")
    private val expires = "2027-03-10T18:00:00Z"
    private fun ok(kind: String, vararg input: Pair<String, String>) = DeviceCommands.buildPayload(kind, mapOf(*input), now)

    @Test
    fun `every kind builds the website's payload with expires_at 24 h ahead, without milliseconds`() {
        for (k in listOf("lock", "unlock", "apply_rules", "status", "release", "locate")) {
            assertEquals(Built.Ok(mapOf("expires_at" to expires)), ok(k), k)
        }
        assertEquals(Built.Ok(mapOf("on" to true, "expires_at" to expires)), ok("bedtime", "on" to "true"))
        assertEquals(Built.Ok(mapOf("on" to false, "expires_at" to expires)), ok("bedtime", "on" to "false"))
        assertEquals(Built.Ok(mapOf("minutes" to 30, "expires_at" to expires)), ok("bonus", "minutes" to " 30 "))
        assertEquals(Built.Ok(mapOf("minutes" to 60, "expires_at" to expires)), ok("setup_mode", "minutes" to "60"))
        assertEquals(Built.Ok(mapOf("minutes" to 0, "expires_at" to expires)), ok("setup_mode", "minutes" to "0"))
        assertEquals(Built.Ok(mapOf("mode" to "on", "expires_at" to expires)), ok("data", "mode" to "on"))
        assertEquals(Built.Ok(mapOf("mode" to "off", "expires_at" to expires)), ok("data", "mode" to "off"))
        assertEquals(Built.Ok(mapOf("mode" to "add", "mb" to 100, "expires_at" to expires)), ok("data", "mode" to "add", "mb" to "100"))
    }

    @Test
    fun `out-of-range input is refused with the website's words`() {
        assertEquals(Built.Error("Unknown command."), ok("wipe"))
        assertEquals(Built.Error("Choose bedtime on or off."), ok("bedtime"))
        assertEquals(Built.Error("Bonus time must be 1 to 240 minutes."), ok("bonus", "minutes" to "0"))
        assertEquals(Built.Error("Bonus time must be 1 to 240 minutes."), ok("bonus", "minutes" to "241"))
        assertEquals(Built.Error("Setup mode must be 0 to 240 minutes."), ok("setup_mode", "minutes" to "-1"))
        assertEquals(Built.Error("Choose data on, off or add."), ok("data", "mode" to "max"))
        assertEquals(Built.Error("Extra data must be 1 to 2048 MB."), ok("data", "mode" to "add", "mb" to "2049"))
        assertEquals(Built.Error("Extra data must be 1 to 2048 MB."), ok("data", "mode" to "add", "mb" to "1.5"))
    }

    @Test
    fun `approve_install builds app_name, minutes and an optional package, and refuses what the phone would`() {
        assertEquals(Built.Ok(mapOf("app_name" to "Duolingo", "minutes" to 60, "expires_at" to expires)), ok("approve_install", "app_name" to "Duolingo", "minutes" to "60"))
        assertEquals(
            Built.Ok(mapOf("app_name" to "Duolingo", "minutes" to 60, "package" to "com.duolingo", "expires_at" to expires)),
            ok("approve_install", "app_name" to "Duolingo", "minutes" to "60", "package" to "com.duolingo"),
        )
        assertEquals(Built.Error("The app's name is missing or too long."), ok("approve_install", "minutes" to "60"))
        assertEquals(Built.Error("The app's name is missing or too long."), ok("approve_install", "app_name" to "a".repeat(101), "minutes" to "60"))
        assertEquals(Built.Error("Install time must be 1 to 240 minutes."), ok("approve_install", "app_name" to "Duolingo", "minutes" to "241"))
        assertEquals(Built.Error("That is not an Android app package name."), ok("approve_install", "app_name" to "Duolingo", "minutes" to "60", "package" to "duolingo"))
        assertEquals("Allow one app install (asked for: Duolingo)", DeviceCommands.describe("approve_install", mapOf("app_name" to "Duolingo", "minutes" to 60)))
    }

    @Test
    fun `sms bodies match the website's smsBody`() {
        assertEquals(Sms.Ok("LOCK"), DeviceCommands.smsBody("LOCK", ""))
        assertEquals(Sms.Ok("UNLOCK"), DeviceCommands.smsBody("UNLOCK", ""))
        assertEquals(Sms.Ok("BEDTIME"), DeviceCommands.smsBody("BEDTIME", ""))
        assertEquals(Sms.Ok("STATUS"), DeviceCommands.smsBody("STATUS", "9"))
        assertEquals(Sms.Ok("DATA ON"), DeviceCommands.smsBody("DATA_ON", ""))
        assertEquals(Sms.Ok("DATA OFF"), DeviceCommands.smsBody("DATA_OFF", ""))
        assertEquals(Sms.Ok("BONUS 30"), DeviceCommands.smsBody("BONUS", " 30 "))
        assertEquals(Sms.Ok("DATA +50"), DeviceCommands.smsBody("DATA_ADD", "50"))
        assertEquals(Sms.Error("Bonus time must be 1 to 240 minutes."), DeviceCommands.smsBody("BONUS", "241"))
        assertEquals(Sms.Error("Bonus time must be 1 to 240 minutes."), DeviceCommands.smsBody("BONUS", ""))
        assertEquals(Sms.Error("Extra data must be 1 to 2048 MB."), DeviceCommands.smsBody("DATA_ADD", "0"))
        assertEquals(Sms.Error("Choose a command."), DeviceCommands.smsBody("WIPE", ""))
        assertEquals(DeviceCommands.SMS_CHOICES.keys.toList(), listOf("LOCK", "UNLOCK", "BEDTIME", "BONUS", "DATA_ADD", "DATA_ON", "DATA_OFF", "STATUS"))
    }

    @Test
    fun `history, location and code helpers read like the website`() {
        assertEquals("Bedtime on", DeviceCommands.describe("bedtime", mapOf("on" to true)))
        assertEquals("Bonus 30 min", DeviceCommands.describe("bonus", mapOf("minutes" to 30L)))
        assertEquals("Add 100 MB data", DeviceCommands.describe("data", mapOf("mode" to "add", "mb" to 100L)))
        assertEquals("End setup mode", DeviceCommands.describe("setup_mode", mapOf("minutes" to 0L)))
        assertEquals("Setup mode 60 min", DeviceCommands.describe("setup_mode", mapOf("minutes" to 60L)))
        assertEquals("Removed Novrin", DeviceCommands.describe("release", emptyMap()))
        assertEquals("Waiting", DeviceCommands.commandStatus("queued").label)
        assertEquals("Failed", DeviceCommands.commandStatus("failed").label)
        val t = Instant.parse("2027-03-09T18:00:00Z").toEpochMilli()
        assertEquals("Last seen here 5 min ago (within 30 m)", DeviceCommands.locationText("2027-03-09T17:55:00Z", 29.6, t))
        assertEquals("Last seen here just now", DeviceCommands.locationText("2027-03-09T18:00:00Z", null, t))
        assertEquals("https://www.openstreetmap.org/?mlat=6.5244&mlon=3#map=17/6.5244/3", DeviceCommands.mapUrl(6.5244, 3.0))
        assertEquals("1234 5678", DeviceCommands.formatEnrolCode("12345678"))
        assertEquals("29:59", DeviceCommands.countdown(t + 1_799_000, t))
        assertNull(DeviceCommands.countdown(t, t))
        assertEquals(4_000L, DeviceCommands.refreshDelayMs(true))
        assertEquals(30_000L, DeviceCommands.refreshDelayMs(false))
    }
}
