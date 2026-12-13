package org.aevora.kids.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.aevora.kids.rules.Commands
import org.aevora.kids.rules.SignedCommand
import org.aevora.kids.store.Settings
import org.aevora.kids.testing.FakeHttp
import org.aevora.kids.testing.MemoryStore
import org.aevora.kids.testing.RecordingActions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant

class SyncEngineTest {
    private val key = ByteArray(32) { it.toByte() }
    private val deviceId = "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f"
    private val now = Instant.parse("2027-03-10T12:00:00Z").toEpochMilli()
    private val http = FakeHttp()
    private val settings = Settings(MemoryStore())
    private val actions = RecordingActions()
    private val engine = SyncEngine(Backend(FakeHttp.BASE, "pk", http, { now }, settings), settings, actions, { now })

    @BeforeEach
    fun setUp() {
        settings.hotpSecret = ByteArray(20)
        settings.deviceId = deviceId
        settings.childId = "0b9a6f62-1111-4a2b-8c3d-000000000001"
        settings.deviceEmail = "device@devices.aevora.invalid"
        settings.devicePassword = "pw"
        settings.commandKey = key
        http.on("POST", "/auth/v1/token?grant_type=password", 200, """{"access_token":"at","refresh_token":"rt","expires_in":3600}""")
        http.on("POST", "/rest/v1/rpc/", 204, "")
        http.on("GET", "/rest/v1/command", 200, "[]")
        http.on("GET", "/rest/v1/rule_set", 200, "[]")
        http.on("GET", "/rest/v1/data_rule", 200, "[]")
        http.on("GET", "/rest/v1/approved_contact", 200, "[]")
        http.on("GET", "/rest/v1/parent_number", 200, "[]")
    }

    private fun signed(id: String, kind: String, expires: String = "2027-03-10T18:00:00Z", extra: Map<String, Any> = emptyMap()): SignedCommand {
        val c = SignedCommand(id, deviceId, kind, extra + ("expires_at" to expires), "")
        return c.copy(signature = Commands.sign(key, c))
    }

    private fun json(c: SignedCommand) = buildJsonObject {
        put("id", c.id); put("device_id", c.deviceId); put("kind", c.kind); put("signature", c.signature)
        put("payload", buildJsonObject {
            c.payload.forEach { (k, v) -> when (v) { is String -> put(k, v); is Int -> put(k, v); is Boolean -> put(k, v) } }
        })
    }.toString()

    private fun queue(vararg cmds: String) = http.on("GET", "/rest/v1/command", 200, cmds.joinToString(",", "[", "]"))

    private fun acks() = http.requests.filter { it.url.endsWith("/rpc/device_ack_command") }.map {
        val o = Json.parseToJsonElement(it.body!!).jsonObject
        o.getValue("p_command_id").jsonPrimitive.content to o.getValue("p_status").jsonPrimitive.content
    }

    @Test
    fun `a verified command runs and is acked done, after heartbeat and before rules`() {
        queue(json(signed("c1", "lock")))
        assertEquals(SyncEngine.Outcome.OK, engine.cycle())
        assertEquals(listOf("lock"), actions.calls)
        assertEquals(listOf("c1" to "done"), acks())
        val paths = http.paths().filter { !it.startsWith("/auth") }
        assertTrue(paths[0].startsWith("/rest/v1/rpc/device_heartbeat"), paths.toString())
        assertTrue(paths[1].startsWith("/rest/v1/command?device_id=eq.$deviceId&status=eq.queued"), paths.toString())
        assertTrue(paths.indexOfFirst { it.startsWith("/rest/v1/rule_set") } > paths.indexOfFirst { it.contains("ack") })
        assertEquals("Bearer at", http.requests.last().headers["Authorization"])
    }

    @Test
    fun `a tampered command is acked failed and never runs`() {
        val c = signed("c2", "bonus", extra = mapOf("minutes" to 5))
        queue(json(c.copy(payload = c.payload + ("minutes" to 240))))
        engine.cycle()
        assertEquals(emptyList<String>(), settings.pendingCommands)
        assertEquals(listOf("c2" to "failed"), acks())
        assertEquals(1, settings.tamperEvents)
    }

    @Test
    fun `an expired command is refused`() {
        queue(json(signed("c3", "lock", expires = "2027-03-10T12:00:00Z")))
        engine.cycle()
        assertEquals(emptyList<String>(), actions.calls)
        assertEquals(listOf("c3" to "failed"), acks())
    }

    @Test
    fun `a command id already run is never run again`() {
        queue(json(signed("c4", "lock")))
        engine.cycle()
        engine.cycle()
        assertEquals(listOf("lock"), actions.calls)
        assertEquals(listOf("c4" to "done", "c4" to "done"), acks())
    }

    @Test
    fun `bonus and data commands are recorded like the SMS ones`() {
        queue(json(signed("c5", "bonus", extra = mapOf("minutes" to 30))), json(signed("c6", "data", extra = mapOf("mode" to "add", "mb" to 50))))
        engine.cycle()
        assertEquals(listOf("$now|BONUS|30", "$now|DATA|+50"), settings.pendingCommands)
    }

    @Test
    fun `parent numbers from the server replace the local list`() {
        settings.parentNumbers = setOf("+2348000000000")
        http.on("GET", "/rest/v1/parent_number", 200,
            """[{"phone":"0803 123 4567","can_send_sms_commands":true},{"phone":"+2348099999999","can_send_sms_commands":false},{"phone":"Mum","can_send_sms_commands":true}]""")
        http.on("GET", "/rest/v1/rule_set", 200, """[{"earn_rate":0.5}]""")
        engine.cycle()
        assertEquals(setOf("+2348031234567"), settings.parentNumbers)
        assertEquals("""[{"earn_rate":0.5}]""", settings.cachedRules("rule_set"))
    }

    @Test
    fun `offline - uploads stay queued until the network returns`() {
        val q = UploadQueue(settings)
        q.enqueue("/rest/v1/request", buildJsonObject { put("child_id", "c"); put("kind", "more_time") })
        http.offline = true
        assertEquals(SyncEngine.Outcome.OFFLINE, engine.cycle())
        assertEquals(1, q.size)

        http.offline = false
        http.on("POST", "/rest/v1/request", 201, "")
        assertEquals(SyncEngine.Outcome.OK, engine.cycle())
        assertEquals(0, q.size)
        val up = http.requests.single { it.url.endsWith("/rest/v1/request") }
        assertEquals("resolution=ignore-duplicates", up.headers["Prefer"])
        assertEquals(36, Json.parseToJsonElement(up.body!!).jsonObject.getValue("id").jsonPrimitive.content.length)
    }
}
