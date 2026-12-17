package org.novrin.parent.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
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
import org.novrin.parent.domain.Requests
import org.novrin.parent.ui.FakeDevices
import java.io.File
import javax.crypto.KeyGenerator

class RequestsRepositoryTest {
    @TempDir lateinit var dir: File
    private val server = MockWebServer()
    private val now = 1_800_000_000_000L
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val sent = mutableListOf<Triple<String, String, Map<String, String>>>()
    private var sendOutcome: Outcome = Outcome.Done()
    private val failing = mutableSetOf<String>()
    private val throwing = mutableSetOf<String>()
    private val devices = object : DevicesSource by FakeDevices() {
        override fun sendCommand(deviceId: String, kind: String, input: Map<String, String>): Outcome =
            (if (deviceId in throwing) throw RuntimeException("boom") else if (deviceId in failing) Outcome.Failed("no") else sendOutcome).also { sent += Triple(deviceId, kind, input) }
    }

    private fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()
    private fun repo() = RequestsRepository(
        Supabase(server.url("/").toString(), "pub-key", OkHttpClient(), EncryptedFileSessionStore(File(dir, "s.bin"), AesGcmCipher { key })
            .also { it.save(Session("access", "refresh", now / 1000 + 3600, "user-1")) }) { now },
        devices,
    ) { now }
    private fun query(r: RecordedRequest) = r.url.encodedPath + "?" + r.url.query
    private fun body(r: RecordedRequest) = Json.parseToJsonElement(r.body!!.utf8()).jsonObject

    @BeforeEach fun start() = server.start()
    @AfterEach fun stop() = server.close()

    @Test fun `approving more time records it on a pending request only, then sends bonus to each active device`() {
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"more_time","detail":{"minutes":45}}]"""))
        server.enqueue(ok("""[{"id":"d1"},{"id":"d2"}]"""))

        assertEquals(Decision(Requests.APPROVED, false), repo().decide("r1", approve = true))

        assertEquals("/rest/v1/parent?select=id&auth_user_id=eq.user-1", query(server.takeRequest()))
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertEquals("/rest/v1/request?id=eq.r1&status=eq.pending&select=child_id,kind,detail", query(patch))
        val b = body(patch)
        assertEquals("approved", b.getValue("status").jsonPrimitive.content)
        assertEquals("p1", b.getValue("decided_by").jsonPrimitive.content)
        assertEquals("2027-01-15T08:00:00Z", b.getValue("decided_at").jsonPrimitive.content)
        assertEquals("/rest/v1/device?select=id&child_id=eq.c1&owner_status=eq.active", query(server.takeRequest()))
        assertEquals(listOf(Triple("d1", "bonus", mapOf("minutes" to "45")), Triple("d2", "bonus", mapOf("minutes" to "45"))), sent)
    }

    @Test fun `approving more data sends data add with the default 50 MB`() {
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"more_data","detail":null}]"""))
        server.enqueue(ok("""[{"id":"d1"}]"""))
        assertEquals(Decision(Requests.APPROVED, false), repo().decide("r1", approve = true))
        assertEquals(listOf(Triple("d1", "data", mapOf("mode" to "add", "mb" to "50"))), sent)
    }

    @Test fun `denying records denied and sends nothing`() {
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"more_time","detail":{}}]"""))
        assertEquals(Decision(Requests.DENIED, false), repo().decide("r1", approve = false))
        server.takeRequest()
        assertEquals("denied", body(server.takeRequest()).getValue("status").jsonPrimitive.content)
        assertEquals(emptyList<Any>(), sent)
        assertEquals(2, server.requestCount)
    }

    @Test fun `a request already decided changes nothing`() {
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("[]"))
        assertEquals(Decision(Requests.ALREADY, false), repo().decide("r1", approve = true))
        assertEquals(emptyList<Any>(), sent)
    }

    @Test fun `when a device cannot be sent the extra time the request goes back to pending`() {
        sendOutcome = Outcome.Failed("no")
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"more_time","detail":{}}]"""))
        server.enqueue(ok("""[{"id":"d1"}]"""))
        server.enqueue(ok(""))

        assertEquals(Decision(Requests.SEND_FAILED, true), repo().decide("r1", approve = true))

        repeat(3) { server.takeRequest() }
        val back = server.takeRequest()
        assertEquals("/rest/v1/request?id=eq.r1&status=eq.approved", query(back))
        val b = body(back)
        assertEquals("pending", b.getValue("status").jsonPrimitive.content)
        assertEquals(JsonNull, b.getValue("decided_by"))
        assertEquals(JsonNull, b.getValue("decided_at"))
        assertEquals(listOf(Triple("d1", "bonus", mapOf("minutes" to "30"))), sent)
    }

    @Test fun `trying again after one of two phones failed sends the extra time only to the phone that missed it`() {
        failing += "d2"
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"more_time","detail":{"minutes":45,"reason":"maths"}}]"""))
        server.enqueue(ok("""[{"id":"d1"},{"id":"d2"}]"""))
        server.enqueue(ok(""))

        assertEquals(Decision(Requests.SEND_FAILED, true), repo().decide("r1", approve = true))

        repeat(3) { server.takeRequest() }
        val back = server.takeRequest()
        assertEquals("/rest/v1/request?id=eq.r1&status=eq.approved", query(back))
        val written = body(back).getValue("detail").jsonObject
        assertEquals(Json.parseToJsonElement("""{"minutes":45,"reason":"maths","sent_to":["d1"]}"""), written)

        // The parent taps Approve again; d2 is reachable now. The row comes back with what was written above.
        failing.clear()
        sent.clear()
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"more_time","detail":$written}]"""))
        server.enqueue(ok("""[{"id":"d1"},{"id":"d2"}]"""))

        assertEquals(Decision(Requests.APPROVED, false), repo().decide("r1", approve = true))
        assertEquals(listOf(Triple("d2", "bonus", mapOf("minutes" to "45"))), sent)
        assertEquals(7, server.requestCount)
    }

    @Test fun `a phone that throws does not make the request forget the phones that got it`() {
        throwing += "d2"
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"more_time","detail":{"minutes":30}}]"""))
        server.enqueue(ok("""[{"id":"d1"},{"id":"d2"}]"""))
        server.enqueue(ok(""))

        assertEquals(Decision(Requests.SEND_FAILED, true), repo().decide("r1", approve = true))

        repeat(3) { server.takeRequest() }
        val back = server.takeRequest()
        assertEquals("pending", body(back).getValue("status").jsonPrimitive.content)
        assertEquals(Json.parseToJsonElement("""{"minutes":30,"sent_to":["d1"]}"""), body(back).getValue("detail").jsonObject)
    }

    @Test fun `a second failure keeps the phones that got it before and adds the ones that got it now`() {
        failing += "d3"
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"more_data","detail":{"mb":100,"sent_to":["d1"]}}]"""))
        server.enqueue(ok("""[{"id":"d1"},{"id":"d2"},{"id":"d3"}]"""))
        server.enqueue(ok(""))

        assertEquals(Decision(Requests.SEND_FAILED, true), repo().decide("r1", approve = true))

        assertEquals(listOf("d2", "d3"), sent.map { it.first })
        repeat(3) { server.takeRequest() }
        val b = body(server.takeRequest())
        assertEquals("pending", b.getValue("status").jsonPrimitive.content)
        assertEquals(Json.parseToJsonElement("""{"mb":100,"sent_to":["d1","d2"]}"""), b.getValue("detail"))
    }

    @Test fun `when every phone already got it, approving again just approves`() {
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"more_time","detail":{"sent_to":["d1","d2"]}}]"""))
        server.enqueue(ok("""[{"id":"d1"},{"id":"d2"}]"""))
        assertEquals(Decision(Requests.APPROVED, false), repo().decide("r1", approve = true))
        assertEquals(emptyList<Any>(), sent)
        assertEquals(3, server.requestCount)
    }

    @Test fun `approving an install sends approve_install to the child's active Android phones only, never a Windows laptop`() {
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"install_app","detail":{"app_name":"Duolingo","package":"com.duolingo"}}]"""))
        server.enqueue(ok("""[{"id":"d1","platform":"android"},{"id":"w1","platform":"windows"}]"""))

        assertEquals(Decision(Requests.APPROVED, false), repo().decide("r1", approve = true))

        repeat(2) { server.takeRequest() }
        assertEquals("/rest/v1/device?select=id,platform&child_id=eq.c1&owner_status=eq.active", query(server.takeRequest()))
        assertEquals(listOf(Triple("d1", "approve_install", mapOf("app_name" to "Duolingo", "minutes" to "60", "package" to "com.duolingo"))), sent)
    }

    @Test fun `approving an install with no active Android phone records it and says there is no phone to send it to`() {
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"install_app","detail":{"app_name":"Duolingo"}}]"""))
        server.enqueue(ok("""[{"id":"w1","platform":"windows"}]"""))

        assertEquals(Decision(Requests.NO_PHONE, false), repo().decide("r1", approve = true))

        server.takeRequest()
        assertEquals("approved", body(server.takeRequest()).getValue("status").jsonPrimitive.content)
        assertEquals(emptyList<Any>(), sent)
        assertEquals(3, server.requestCount)
    }

    @Test fun `approving an install with a blank name records it and says there was nothing to send`() {
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"install_app","detail":{"app_name":"  "}}]"""))

        assertEquals(Decision(Requests.NOTHING_TO_SEND, false), repo().decide("r1", approve = true))
        assertEquals(emptyList<Any>(), sent)
        assertEquals(2, server.requestCount)
    }

    @Test fun `when the phone cannot be sent the install approval the request goes back to pending`() {
        sendOutcome = Outcome.Failed("no")
        server.enqueue(ok("""[{"id":"p1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1","kind":"install_app","detail":{"app_name":"Duolingo"}}]"""))
        server.enqueue(ok("""[{"id":"d1","platform":"android"}]"""))
        server.enqueue(ok(""))

        assertEquals(Decision(Requests.SEND_FAILED_INSTALL, true), repo().decide("r1", approve = true))
        repeat(3) { server.takeRequest() }
        assertEquals("pending", body(server.takeRequest()).getValue("status").jsonPrimitive.content)
    }

    @Test fun `loads the website's three queries`() {
        server.enqueue(ok("""[{"id":"c1","name":"Ada"}]"""))
        server.enqueue(ok("""[{"id":"r1","child_id":"c1","kind":"more_time","detail":{"minutes":20},"created_at":"2027-01-15T07:00:00Z"}]"""))
        server.enqueue(ok("[]"))
        val p = repo().load()
        assertEquals(mapOf("c1" to "Ada"), p.names)
        assertEquals("r1", p.pending.single().id)
        assertEquals("/rest/v1/child?select=id,name", query(server.takeRequest()))
        assertEquals("/rest/v1/request?select=id,child_id,kind,detail,created_at&status=eq.pending&order=created_at", query(server.takeRequest()))
        assertEquals("/rest/v1/request?select=id,child_id,kind,detail,status,created_at,decided_at&status=neq.pending&order=decided_at.desc&limit=20", query(server.takeRequest()))
    }
}
