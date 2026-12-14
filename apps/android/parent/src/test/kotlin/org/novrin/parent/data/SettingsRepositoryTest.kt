package org.novrin.parent.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.novrin.parent.auth.AesGcmCipher
import org.novrin.parent.auth.EncryptedFileSessionStore
import org.novrin.parent.auth.Session
import org.novrin.parent.domain.ParentNumbers
import org.novrin.parent.ui.FakeDevices
import java.io.File
import javax.crypto.KeyGenerator

class SettingsRepositoryTest {
    @TempDir lateinit var dir: File
    private val server = MockWebServer()
    private val now = 1_800_000_000_000L
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val sent = mutableListOf<Pair<String, String>>()
    private var sendOutcome: Outcome = Outcome.Done()
    private val devices = object : DevicesSource by FakeDevices() {
        override fun sendCommand(deviceId: String, kind: String, input: Map<String, String>): Outcome = sendOutcome.also { sent += deviceId to kind }
    }

    private fun ok(body: String = "") = MockResponse.Builder().code(200).body(body).build()
    private fun repo() = SettingsRepository(
        Supabase(server.url("/").toString(), "pub-key", OkHttpClient(), EncryptedFileSessionStore(File(dir, "s.bin"), AesGcmCipher { key })
            .also { it.save(Session("access", "refresh", now / 1000 + 3600, "user-1")) }) { now },
        devices,
    )
    private fun query(r: RecordedRequest) = r.url.encodedPath + "?" + r.url.query
    private fun body(r: RecordedRequest) = Json.parseToJsonElement(r.body!!.utf8()).jsonObject

    @BeforeEach fun start() = server.start()
    @AfterEach fun stop() = server.close()

    @Test fun `adding normalises the number, inserts it for the family, then sends apply_rules to the family's active devices only`() {
        server.enqueue(ok("""[{"family_id":"f1"}]"""))
        server.enqueue(ok())
        server.enqueue(ok("""[{"id":"c1"},{"id":"c2"}]"""))
        server.enqueue(ok("""[{"id":"d1"},{"id":"d2"}]"""))

        assertEquals(Decision(ParentNumbers.SAVED, false), repo().add(" 0803 123 4567 ", canSendSmsCommands = false))

        assertEquals("/rest/v1/parent?select=family_id&auth_user_id=eq.user-1", query(server.takeRequest()))
        val insert = server.takeRequest()
        assertEquals("POST", insert.method)
        assertEquals("/rest/v1/parent_number", insert.url.encodedPath)
        val b = body(insert)
        assertEquals("f1", b.getValue("family_id").jsonPrimitive.content)
        assertEquals("+2348031234567", b.getValue("phone").jsonPrimitive.content)
        assertEquals(false, b.getValue("can_send_sms_commands").jsonPrimitive.boolean)
        assertEquals("/rest/v1/child?select=id", query(server.takeRequest()))
        assertEquals("/rest/v1/device?select=id&child_id=in.(c1,c2)&owner_status=eq.active", query(server.takeRequest()))
        assertEquals(listOf("d1" to "apply_rules", "d2" to "apply_rules"), sent)
    }

    @Test fun `a number already on the list (23505) gives the website's duplicate words and tells no device`() {
        server.enqueue(ok("""[{"family_id":"f1"}]"""))
        server.enqueue(MockResponse.Builder().code(409).body("""{"code":"23505","message":"duplicate key value violates unique constraint"}""").build())

        assertEquals(Decision(ParentNumbers.DUPLICATE, true), repo().add("08031234567", canSendSmsCommands = true))
        assertEquals(2, server.requestCount)
        assertEquals(emptyList<Any>(), sent)
    }

    @Test fun `any other insert failure is the website's could-not-add words`() {
        server.enqueue(ok("""[{"family_id":"f1"}]"""))
        server.enqueue(MockResponse.Builder().code(409).body("""{"code":"23503"}""").build())
        assertEquals(Decision(ParentNumbers.ADD_FAILED, true), repo().add("08031234567", canSendSmsCommands = true))
    }

    @Test fun `a bad number is refused before anything is sent`() {
        assertEquals(Decision(ParentNumbers.PHONE_ERROR, true), repo().add("0803ABC4567", canSendSmsCommands = true))
        assertEquals(0, server.requestCount)
    }

    @Test fun `removing deletes within the family and says when the devices could not all be told`() {
        sendOutcome = Outcome.Failed("no key")
        server.enqueue(ok("""[{"family_id":"f1"}]"""))
        server.enqueue(ok())
        server.enqueue(ok("""[{"id":"c1"}]"""))
        server.enqueue(ok("""[{"id":"d1"}]"""))

        assertEquals(Decision(ParentNumbers.REMOVED_OFFLINE, false), repo().remove("n1"))

        server.takeRequest()
        val del = server.takeRequest()
        assertEquals("DELETE", del.method)
        assertEquals("/rest/v1/parent_number?id=eq.n1&family_id=eq.f1", query(del))
        assertEquals(listOf("d1" to "apply_rules"), sent)
    }

    @Test fun `the SMS toggle patches within the family, and with no children there is no device to tell`() {
        server.enqueue(ok("""[{"family_id":"f1"}]"""))
        server.enqueue(ok())
        server.enqueue(ok("[]"))

        assertEquals(Decision(ParentNumbers.SAVED, false), repo().setSmsCommands("n1", can = true))

        server.takeRequest()
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("/rest/v1/parent_number?id=eq.n1&family_id=eq.f1", query(patch))
        assertEquals(true, body(patch).getValue("can_send_sms_commands").jsonPrimitive.boolean)
        assertEquals(3, server.requestCount)
        assertEquals(emptyList<Any>(), sent)
    }
}
