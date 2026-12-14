package org.novrin.parent.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.novrin.parent.auth.AesGcmCipher
import org.novrin.parent.auth.EncryptedFileSessionStore
import org.novrin.parent.auth.Session
import org.novrin.parent.domain.ScheduleRules
import org.novrin.parent.ui.FakeDevices
import java.io.File
import javax.crypto.KeyGenerator

class ScheduleRepositoryTest {
    @TempDir lateinit var dir: File
    private val server = MockWebServer()
    private val now = 1_800_000_000_000L
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val sentTo = mutableListOf<Pair<String, String>>()
    private var sendOutcome: Outcome = Outcome.Done()
    private val devices = object : DevicesSource by FakeDevices() {
        override fun sendCommand(deviceId: String, kind: String, input: Map<String, String>): Outcome = sendOutcome.also { sentTo += deviceId to kind }
    }

    private fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()
    private fun repo() = ScheduleRepository(
        Supabase(server.url("/").toString(), "pub-key", OkHttpClient(), EncryptedFileSessionStore(File(dir, "s.bin"), AesGcmCipher { key })
            .also { it.save(Session("access", "refresh", now / 1000 + 3600, "user-1")) }) { now },
        devices,
    )
    private fun query() = server.takeRequest().url.let { it.encodedPath + "?" + it.query }

    @BeforeEach fun start() = server.start()
    @AfterEach fun stop() = server.close()

    @Test fun `reads the child's rule_set columns and the apps of the child's devices`() {
        server.enqueue(ok("""[{"modes":{"slots":[]},"app_categories":{"com.a.b":"blocked"},"daily_caps":{"fun_weekend":90}}]"""))
        server.enqueue(ok("""[{"id":"d1"},{"id":"d2"}]"""))
        server.enqueue(ok("""[{"package":"com.a.b","label":"AB","system":false},{"package":"com.c.d","label":"","system":true}]"""))
        val r = repo()

        val stored = r.stored("c1")
        assertEquals(ScheduleRules.Caps(null, 90), ScheduleRules.parseCaps(stored.dailyCaps))
        assertEquals(mapOf("com.a.b" to "blocked"), ScheduleRules.parseCategories(stored.appCategories))
        assertEquals(listOf(ScheduleRules.Reported("com.a.b", "AB", false), ScheduleRules.Reported("com.c.d", "", true)), r.apps("c1"))

        assertEquals("/rest/v1/rule_set?select=modes,app_categories,daily_caps&child_id=eq.c1", query())
        assertEquals("/rest/v1/device?select=id&child_id=eq.c1", query())
        assertEquals("/rest/v1/device_app?select=package,label,system&device_id=in.(d1,d2)", query())
    }

    @Test fun `a child with no rule_set row and no devices reads as empty`() {
        server.enqueue(ok("[]"))
        server.enqueue(ok("[]"))
        val r = repo()
        assertEquals(ScheduleRules.Stored(), r.stored("c1"))
        assertEquals(emptyList<ScheduleRules.Reported>(), r.apps("c1"))
        assertEquals(2, server.requestCount)
    }

    @Test fun `upsert writes exactly one column on child_id`() {
        server.enqueue(MockResponse.Builder().code(201).body("").build())
        repo().upsert("c1", "daily_caps", JsonObject(mapOf("fun_weekend" to JsonPrimitive(60))))
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/rest/v1/rule_set?on_conflict=child_id", req.url.encodedPath + "?" + req.url.query)
        assertEquals("resolution=merge-duplicates,return=minimal", req.headers["Prefer"])
        assertEquals(Json.parseToJsonElement("""{"child_id":"c1","daily_caps":{"fun_weekend":60}}"""), Json.parseToJsonElement(req.body!!.utf8()))
    }

    @Test fun `device_controls is read alone, and an absent row reads as empty`() {
        server.enqueue(ok("""[{"device_controls":{"camera":false}}]"""))
        server.enqueue(ok("[]"))
        val r = repo()
        assertEquals(Json.parseToJsonElement("""{"camera":false}"""), r.deviceControls("c1"))
        assertEquals(JsonObject(emptyMap()), r.deviceControls("c2"))
        assertEquals("/rest/v1/rule_set?select=device_controls&child_id=eq.c1", query())
    }

    @Test fun `apply_rules goes only to the child's active devices, each one`() {
        server.enqueue(ok("""[{"id":"d1"},{"id":"d3"}]"""))
        assertTrue(repo().issueToActiveDevices("c1"))
        assertEquals("/rest/v1/device?select=id&child_id=eq.c1&owner_status=eq.active", query())
        assertEquals(listOf("d1" to "apply_rules", "d3" to "apply_rules"), sentTo)
    }

    @Test fun `a refused command or an unreachable server is false, never thrown`() {
        server.enqueue(ok("""[{"id":"d1"},{"id":"d2"}]"""))
        sendOutcome = Outcome.Failed("This device cannot receive commands.")
        assertFalse(repo().issueToActiveDevices("c1"))
        assertEquals(2, sentTo.size, "every device is still tried")

        server.enqueue(MockResponse.Builder().code(500).body("{}").build())
        assertFalse(repo().issueToActiveDevices("c1"))
    }
}
