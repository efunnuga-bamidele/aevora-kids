package org.novrin.parent.data

import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.novrin.parent.auth.AesGcmCipher
import org.novrin.parent.auth.EncryptedFileSessionStore
import org.novrin.parent.auth.Session
import org.novrin.parent.domain.DataRules
import org.novrin.parent.ui.FakeDevices
import java.io.File
import javax.crypto.KeyGenerator

/** The website's tests/save-data-rule.test.ts, ported: which data_rule rows are written or deleted, then apply_rules. */
class DataRepositoryTest {
    @TempDir lateinit var dir: File
    private val server = MockWebServer()
    private val now = 1_800_000_000_000L
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val sentTo = mutableListOf<Pair<String, String>>()
    private val devices = object : DevicesSource by FakeDevices() {
        override fun sendCommand(deviceId: String, kind: String, input: Map<String, String>): Outcome = Outcome.Done().also { sentTo += deviceId to kind }
    }

    private fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()
    private fun repo(): DataRepository {
        val supabase = Supabase(
            server.url("/").toString(), "pub-key", OkHttpClient(),
            EncryptedFileSessionStore(File(dir, "s.bin"), AesGcmCipher { key }).also { it.save(Session("access", "refresh", now / 1000 + 3600, "user-1")) },
        ) { now }
        return DataRepository(supabase, ScheduleRepository(supabase, devices))
    }
    private fun RecordedRequest.line() = method + " " + url.encodedPath + (url.query?.let { "?$it" } ?: "")
    private fun take() = server.takeRequest()
    private fun j(s: String) = Json.parseToJsonElement(s)

    private val whatsapp = """{"id":"r1","kind":"strict_allow","network":"mobile","app":"com.whatsapp","on_date":null,"weekday":null,"limit_mb":null,"time_window":null}"""
    private val cols = "select=id,kind,network,app,on_date,weekday,limit_mb,time_window"

    @BeforeEach fun start() = server.start()
    @AfterEach fun stop() = server.close()

    @Test fun `allowing an app adds exactly one strict_allow row and tells the phones`() {
        server.enqueue(ok("[$whatsapp]"))
        server.enqueue(MockResponse.Builder().code(201).body("").build())
        server.enqueue(ok("""[{"id":"d1"}]"""))
        assertTrue(repo().save("c1", DataRules.Rule("strict_allow", app = "org.khanacademy")))

        assertEquals("GET /rest/v1/data_rule?$cols&child_id=eq.c1&kind=eq.strict_allow", take().line())
        val insert = take()
        assertEquals("POST /rest/v1/data_rule", insert.line())
        assertEquals(
            j("""{"child_id":"c1","kind":"strict_allow","network":"mobile","app":"org.khanacademy","on_date":null,"weekday":null,"limit_mb":null,"time_window":null}"""),
            j(insert.body!!.utf8()),
        )
        assertEquals("GET /rest/v1/device?select=id&child_id=eq.c1&owner_status=eq.active", take().line())
        assertEquals(3, server.requestCount, "no other write")
        assertEquals(listOf("d1" to "apply_rules"), sentTo)
    }

    @Test fun `allowing an app that is already allowed does not add a second row`() {
        server.enqueue(ok("[$whatsapp]"))
        server.enqueue(ok(""))
        server.enqueue(ok("[]"))
        assertTrue(repo().save("c1", DataRules.Rule("strict_allow", app = "com.whatsapp")))
        take()
        val update = take()
        assertEquals("PATCH /rest/v1/data_rule?id=eq.r1&child_id=eq.c1", update.line())
        assertEquals(j(whatsapp.replace(""""id":"r1",""", "")), j(update.body!!.utf8()))
        assertEquals(3, server.requestCount)
    }

    @Test fun `saving over duplicates updates the first and deletes the rest`() {
        server.enqueue(ok("""[{"id":"m1","kind":"monthly","limit_mb":1},{"id":"m2","kind":"monthly","limit_mb":2},{"id":"m3","kind":"monthly","limit_mb":3}]"""))
        server.enqueue(ok(""))
        server.enqueue(ok(""))
        server.enqueue(ok("[]"))
        repo().save("c1", DataRules.Rule("monthly", limitMb = 4))
        take()
        assertEquals("PATCH /rest/v1/data_rule?id=eq.m1&child_id=eq.c1", take().line())
        assertEquals("DELETE /rest/v1/data_rule?id=in.(m2,m3)&child_id=eq.c1", take().line())
    }

    @Test fun `stopping an app removes exactly that one row and tells the phones`() {
        server.enqueue(ok(""))
        server.enqueue(ok("""[{"id":"d1"},{"id":"d2"}]"""))
        assertTrue(repo().remove("c1", "r1"))
        assertEquals("DELETE /rest/v1/data_rule?id=eq.r1&child_id=eq.c1", take().line())
        assertEquals(2, server.requestCount)
        assertEquals(listOf("d1" to "apply_rules", "d2" to "apply_rules"), sentTo)
    }

    @Test fun `a failed write throws and tells no phone`() {
        server.enqueue(ok("[]"))
        server.enqueue(MockResponse.Builder().code(500).body("{}").build())
        assertThrows(HttpException::class.java) { repo().save("c1", DataRules.Rule("daily", limitMb = 5)) }
        assertEquals(2, server.requestCount)
        assertEquals(emptyList<Pair<String, String>>(), sentTo)
    }

    @Test fun `reads the rules, usage and app names of one child`() {
        server.enqueue(ok("""[{"id":"x1","kind":"window","network":"wifi","time_window":{"from":"16:00","to":"19:00"}},$whatsapp]"""))
        server.enqueue(ok("""[{"app":"com.whatsapp","bytes":1500000,"device_id":"d1"},{"app":"com.whatsapp","bytes":500000,"device_id":"d2"}]"""))
        server.enqueue(ok("""[{"id":"d1"}]"""))
        server.enqueue(ok("""[{"package":"com.whatsapp","label":"WhatsApp","system":false},{"package":"org.khan","label":" ","system":false}]"""))
        val r = repo()

        assertEquals(
            listOf(
                DataRules.StoredRule("x1", DataRules.Rule("window", "wifi", timeWindow = DataRules.TimeWindow("16:00", "19:00"))),
                DataRules.StoredRule("r1", DataRules.Rule("strict_allow", app = "com.whatsapp")),
            ),
            r.rules("c1", "wifi"),
        )
        val usage = r.usage("c1", "mobile", "2026-12-01", "2026-12-14")
        assertEquals(listOf(DataRules.AppUsage("com.whatsapp", 2.0)), DataRules.usageByApp(usage))
        val labels = DataRules.appLabels(r.apps("c1"))
        assertEquals(listOf("WhatsApp", "org.khan"), listOf("com.whatsapp", "org.khan").map { DataRules.appName(labels, it) })

        assertEquals("GET /rest/v1/data_rule?$cols&child_id=eq.c1&network=eq.wifi", take().line())
        assertEquals("GET /rest/v1/data_usage?select=app,bytes,device_id&child_id=eq.c1&network=eq.mobile&day=gte.2026-12-01&day=lte.2026-12-14", take().line())
        assertEquals("GET /rest/v1/device?select=id&child_id=eq.c1", take().line())
        assertEquals("GET /rest/v1/device_app?select=package,label,system&device_id=in.(d1)", take().line())
    }
}
