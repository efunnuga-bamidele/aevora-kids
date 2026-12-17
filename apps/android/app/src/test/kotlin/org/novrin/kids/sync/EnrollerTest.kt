package org.novrin.kids.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.novrin.kids.store.EnrolmentState
import org.novrin.kids.store.Settings
import org.novrin.kids.testing.FakeHttp
import org.novrin.kids.testing.MemoryStore
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class EnrollerTest {
    private val http = FakeHttp()
    private val settings = Settings(MemoryStore())
    private val enroller = Enroller(Backend(FakeHttp.BASE, "pk_test", http, { 0L }, settings), settings)

    private val response = """
        {"device_id":"5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f","child_id":"0b9a6f62-1111-4a2b-8c3d-000000000001",
         "email":"device-5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f@devices.novrin.invalid","password":"pw_abc",
         "hotp_secret_hex":"3132333435363738393031323334353637383930","totp_secret_hex":"6161616161616161616161616161616161616161",
         "command_key_hex":"000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f",
         "parent_numbers":["+2348031234567","Mum","0803 999 0000"],"time_zone":"Africa/Lagos"}
    """.trimIndent()

    @Test
    fun `a good code enrols and stores everything from the response`() {
        http.on("POST", "/functions/v1/enrol-device", 200, response)
        assertEquals(Enroller.Outcome.ENROLLED, enroller.enrol("1234 5678", "Redmi 13C"))

        val req = http.requests.single()
        assertEquals("pk_test", req.headers["apikey"])
        val body = Json.parseToJsonElement(req.body!!).jsonObject
        assertEquals("12345678", body.getValue("code").jsonPrimitive.content)
        assertEquals("android", body.getValue("platform").jsonPrimitive.content)

        assertEquals(EnrolmentState.ENROLLED, settings.enrolmentState)
        assertEquals("5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", settings.deviceId)
        assertEquals("0b9a6f62-1111-4a2b-8c3d-000000000001", settings.childId)
        assertEquals("pw_abc", settings.devicePassword)
        assertArrayEquals("12345678901234567890".toByteArray(), settings.hotpSecret)
        assertArrayEquals("aaaaaaaaaaaaaaaaaaaa".toByteArray(), settings.totpSecret)
        assertEquals(32, settings.commandKey!!.size)
        assertEquals(setOf("+2348031234567", "+2348039990000"), settings.parentNumbers)
        assertEquals("Africa/Lagos", settings.timeZone)
    }

    @Test
    fun `a bad code stores nothing`() {
        http.on("POST", "/functions/v1/enrol-device", 400, """{"error":"bad_code"}""")
        assertEquals(Enroller.Outcome.BAD_CODE, enroller.enrol("12345678", "x"))
        assertEquals(EnrolmentState.NOT_ENROLLED, settings.enrolmentState)
        assertNull(settings.deviceId)
    }

    @Test
    fun `throttled, offline and malformed answers do not enrol`() {
        http.on("POST", "/functions/v1/enrol-device", 429, """{"error":"try_later"}""")
        assertEquals(Enroller.Outcome.TRY_LATER, enroller.enrol("12345678", "x"))
        http.on("POST", "/functions/v1/enrol-device", 200, response.replace("\"command_key_hex\":\"00", "\"command_key_hex\":\""))
        assertEquals(Enroller.Outcome.SERVER_ERROR, enroller.enrol("12345678", "x"))
        http.offline = true
        assertEquals(Enroller.Outcome.OFFLINE, enroller.enrol("12345678", "x"))
        assertEquals(EnrolmentState.NOT_ENROLLED, settings.enrolmentState)
    }

    @Test
    fun `a malformed code is refused without a request, and told apart from a wrong one`() {
        for (bad in listOf("1234", "123456789", "1234 567a", "", "1234_5678")) {
            assertEquals(Enroller.Outcome.MALFORMED_CODE, enroller.enrol(bad, "x"), bad)
        }
        assertEquals(0, http.requests.size)
    }

    @Test
    fun `spaces and dashes in the code are ignored`() {
        assertEquals("12345678", Enroller.normaliseCode("1234-5678"))
        assertEquals("12345678", Enroller.normaliseCode(" 12 34 - 56 78 "))
        http.on("POST", "/functions/v1/enrol-device", 200, response)
        assertEquals(Enroller.Outcome.ENROLLED, enroller.enrol("1234-5678", "x"))
        assertEquals("12345678", Json.parseToJsonElement(http.requests.single().body!!).jsonObject.getValue("code").jsonPrimitive.content)
    }

    @Test
    fun `a server error stores nothing`() {
        http.on("POST", "/functions/v1/enrol-device", 500, """{"error":"server"}""")
        assertEquals(Enroller.Outcome.SERVER_ERROR, enroller.enrol("12345678", "x"))
        assertEquals(EnrolmentState.NOT_ENROLLED, settings.enrolmentState)
    }

    @Test
    fun `first enrolment wins - an enrolled phone never calls the server`() {
        settings.hotpSecret = "12345678901234567890".toByteArray()
        assertEquals(Enroller.Outcome.ALREADY_ENROLLED, enroller.enrol("12345678", "x"))
        assertEquals(0, http.requests.size)
    }

    @Test
    fun `a successful enrolment starts an hour of setup mode`() {
        http.on("POST", "/functions/v1/enrol-device", 200, response)
        val at = 1_800_000_000_000L
        val e = Enroller(Backend(FakeHttp.BASE, "pk_test", http, { at }, settings), settings, { at })

        assertEquals(Enroller.Outcome.ENROLLED, e.enrol("12345678", "x"))
        assertEquals(at + 60 * 60_000L, settings.setupModeUntil)
        assertEquals(true, settings.isSetupMode(at + 60 * 60_000L - 1))
        assertEquals(false, settings.isSetupMode(at + 60 * 60_000L))
    }
}
