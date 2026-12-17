package org.novrin.parent.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.novrin.parent.auth.AesGcmCipher
import org.novrin.parent.auth.EncryptedFileSessionStore
import org.novrin.parent.auth.Session
import org.novrin.kids.rules.Commands
import org.novrin.kids.rules.SignedCommand
import org.novrin.kids.rules.VerifyResult
import java.io.File
import java.time.Instant
import javax.crypto.KeyGenerator

class DevicesRepositoryTest {
    @TempDir lateinit var dir: File
    private val server = MockWebServer()
    private val now = Instant.parse("2027-03-09T18:00:00.500Z").toEpochMilli()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private lateinit var store: EncryptedFileSessionStore
    private val vectors = File(System.getProperty("novrin.testVectorsDir") ?: error("novrin.testVectorsDir not set"))
    private val json = Json

    private fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()
    private fun status(code: Int) = MockResponse.Builder().code(code).body("{}").build()
    private fun repo() = DevicesRepository(
        Supabase(server.url("/").toString(), "pub-key", OkHttpClient(), store) { now },
        JsonCache(File(dir, "cache")), { now }, { "0b9a6f62-1111-4a2b-8c3d-000000000001" },
    )
    private fun vectorFile(name: String) = json.parseToJsonElement(File(vectors, name).readText()).jsonObject

    @BeforeEach fun start() {
        server.start()
        store = EncryptedFileSessionStore(File(dir, "session.bin"), AesGcmCipher { key })
        store.save(Session("access", "refresh", now / 1000 + 3600, "user-1"))
    }

    @AfterEach fun stop() = server.close()

    @Test
    fun `signed command rows carry the shared vectors' signatures`() {
        val file = vectorFile("commands.json")
        val commandKey = file.getValue("command_key_hex").jsonPrimitive.content.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val cases = file.getValue("sign").jsonArray
        check(cases.size >= 5)
        for (case in cases) {
            val c = case.jsonObject.getValue("command").jsonObject
            val payload = c.getValue("payload").jsonObject.mapValues { (_, e) ->
                val p = e.jsonPrimitive
                if (p.isString) p.content else p.booleanOrNull ?: p.longOrNull!!
            }
            val row = DevicesRepository.commandRow(commandKey, c.str("id"), c.str("device_id"), c.str("kind"), payload)
            assertEquals(case.jsonObject.str("signature"), row.str("signature"), c.str("id"))
            assertEquals(c.getValue("payload"), row.getValue("payload"))
        }
    }

    @Test
    fun `send command inserts exactly the website's signed row, expiring in 24 h`() {
        server.enqueue(ok("""[{"owner_status":"active","platform":"android","child_id":"c1"}]"""))
        server.enqueue(ok("""[{"command_key":"\\x000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"}]"""))
        server.enqueue(MockResponse.Builder().code(201).body("").build())

        val out = repo().sendCommand("5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", "bonus", mapOf("minutes" to "30"))

        assertEquals(Outcome.Done("Sent. The device will act on it when it next connects."), out)
        server.takeRequest()
        assertEquals("command_key", server.takeRequest().url.queryParameter("select"))
        val insert = server.takeRequest()
        assertEquals("POST", insert.method)
        assertEquals("/rest/v1/command", insert.url.encodedPath)
        // The bonus case of shared/test-vectors/commands.json: same id, device, payload and key, so the same signature.
        assertEquals(
            """{"id":"0b9a6f62-1111-4a2b-8c3d-000000000001","device_id":"5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f","kind":"bonus",""" +
                """"payload":{"minutes":30,"expires_at":"2027-03-10T18:00:00Z"},"signature":"${expectedSignature("bonus", 30)}"}""",
            insert.body!!.utf8(),
        )
    }

    private fun expectedSignature(kind: String, minutes: Int): String {
        val k = (0 until 32).map { it.toByte() }.toByteArray()
        return DevicesRepository.commandRow(k, "0b9a6f62-1111-4a2b-8c3d-000000000001", "5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", kind,
            mapOf("minutes" to minutes, "expires_at" to "2027-03-10T18:00:00Z")).str("signature")
    }

    @Test
    fun `an approve_install row verifies with the phone's own check, and a Windows device is refused it`() {
        server.enqueue(ok("""[{"owner_status":"active","platform":"android","child_id":"c1"}]"""))
        server.enqueue(ok("""[{"command_key":"\\x000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"}]"""))
        server.enqueue(MockResponse.Builder().code(201).body("").build())
        val input = mapOf("app_name" to "Duolingo", "minutes" to "60", "package" to "com.duolingo")

        assertEquals(Outcome.Done("Sent. The device will act on it when it next connects."), repo().sendCommand("5f0c3a8e-1b2d-4c6e-9f10-2a3b4c5d6e7f", "approve_install", input))

        repeat(2) { server.takeRequest() }
        val row = json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        val payload = row.getValue("payload").jsonObject.mapValues { (_, e) -> e.jsonPrimitive.let { p -> if (p.isString) p.content else p.longOrNull!! } }
        assertEquals(mapOf("app_name" to "Duolingo", "minutes" to 60L, "package" to "com.duolingo", "expires_at" to "2027-03-10T18:00:00Z"), payload)
        // The phone's verifier (apps/android/rules Commands.verify, the code the kids app runs), with the same key.
        val k = (0 until 32).map { it.toByte() }.toByteArray()
        val signed = SignedCommand(row.str("id"), row.str("device_id"), row.str("kind"), payload, row.str("signature"))
        assertEquals(VerifyResult.OK, Commands.verify(k, signed, "2027-03-09T18:00:01Z"))
        assertEquals(VerifyResult.BAD_SIGNATURE, Commands.verify(k, signed.copy(payload = payload + ("minutes" to 240L)), "2027-03-09T18:00:01Z"))

        server.enqueue(ok("""[{"owner_status":"active","platform":"windows","child_id":"c1"}]"""))
        assertEquals(Outcome.Failed("Allowing an install is only for an Android phone."), repo().sendCommand("w1", "approve_install", input))
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `locate and release are only for an Android phone in use`() {
        server.enqueue(ok("""[{"owner_status":"active","platform":"windows","child_id":"c1"}]"""))
        assertEquals(Outcome.Failed("Locate is only for an Android phone."), repo().sendCommand("d1", "locate"))
        server.enqueue(ok("""[{"owner_status":"lost","platform":"android","child_id":"c1"}]"""))
        assertEquals(Outcome.Failed("Removing Novrin is only for an Android phone in use."), repo().sendCommand("d1", "release"))
        server.enqueue(ok("""[{"owner_status":"pending","platform":"android","child_id":"c1"}]"""))
        assertEquals(Outcome.Failed("This device cannot receive commands."), repo().sendCommand("d1", "lock"))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `sms text uses the next counter's HOTP code`() {
        val codes = vectorFile("codes.json")
        val hex = codes.getValue("secret_ascii").jsonPrimitive.content.toByteArray().joinToString("") { "%02x".format(it) }
        val counter3 = codes.getValue("hotp").jsonArray.first { it.jsonObject.str("counter") == "3" }.jsonObject.str("code")
        server.enqueue(ok("3"))
        server.enqueue(ok("""[{"hotp_secret":"\\x$hex"}]"""))

        assertEquals(Outcome.Done("NOVRIN BONUS 30 $counter3"), repo().smsText("d1", "BONUS", "30"))
        val rpc = server.takeRequest()
        assertEquals("/rest/v1/rpc/next_sms_counter", rpc.url.encodedPath)
        assertEquals("""{"p_device_id":"d1"}""", rpc.body!!.utf8())
        assertEquals(Outcome.Failed("Extra data must be 1 to 2048 MB."), repo().smsText("d1", "DATA_ADD", "0"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `offline unlock code matches the shared TOTP vectors`() {
        val codes = vectorFile("codes.json")
        val secret = codes.getValue("secret_ascii").jsonPrimitive.content.toByteArray()
        for (v in codes.getValue("totp").jsonArray) {
            val s = v.jsonObject.str("unix_seconds").toLong()
            assertEquals(v.jsonObject.str("code"), DevicesRepository.offlineCode(secret, s * 1000).first, "t=$s")
        }
        assertEquals(1_500L, DevicesRepository.offlineCode(secret, 58_500).second)
    }

    @Test
    fun `delete is only for a device never set up`() {
        val pending = DeviceRow("d1", "c1", "android", null, "pending")
        assertEquals(Outcome.Failed("Could not delete the device. It may already be set up, or gone."), repo().deletePending(pending.copy(ownerStatus = "active")))
        assertEquals(0, server.requestCount)

        server.enqueue(ok("""[{"id":"d1"}]"""))
        assertEquals(Outcome.Done(), repo().deletePending(pending))
        val r = server.takeRequest()
        assertEquals("DELETE", r.method)
        assertEquals("eq.pending", r.url.queryParameter("owner_status"))
        assertEquals("eq.d1", r.url.queryParameter("id"))

        server.enqueue(ok("[]"))
        assertEquals(Outcome.Failed("Could not delete the device. It may already be set up, or gone."), repo().deletePending(pending))
    }

    @Test
    fun `a write refreshes the session after a 401 and is sent once more`() {
        server.enqueue(status(401))
        server.enqueue(ok("""{"access_token":"new-access","refresh_token":"new-refresh","expires_in":3600,"user":{"id":"user-1"}}"""))
        server.enqueue(MockResponse.Builder().code(201).body("").build())
        val supabase = Supabase(server.url("/").toString(), "pub-key", OkHttpClient(), store) { now }

        supabase.post("/rest/v1/command", """{"a":1}""", prefer = "return=minimal")

        val first = server.takeRequest()
        assertEquals("Bearer access", first.headers["Authorization"])
        assertEquals("/auth/v1/token", server.takeRequest().url.encodedPath)
        val retry = server.takeRequest()
        assertEquals("POST", retry.method)
        assertEquals("Bearer new-access", retry.headers["Authorization"])
        assertEquals("return=minimal", retry.headers["Prefer"])
        assertEquals("""{"a":1}""", retry.body!!.utf8())
        assertEquals(3, server.requestCount)
    }

    private fun raised(message: String) =
        MockResponse.Builder().code(400).body("""{"code":"P0001","details":null,"hint":null,"message":"$message"}""").build()

    @Test
    fun `the server's refusals are said in plain words`() {
        server.enqueue(raised("device not found or already enrolled"))
        assertEquals(
            CodeOutcome.Failed("This device is already linked, or was removed. Refresh the list."),
            repo().renewCode(DeviceRow("d9", "c1", "android", null, "pending", null, null, null), "Tobi"),
        )
        server.enqueue(ok("[]"))
        server.enqueue(raised("not your child"))
        assertEquals(CodeOutcome.Failed("This child is not on your account. Sign out and in again."), repo().addDevice(ChildNameRow("c1", "Tobi"), "android"))
        server.enqueue(raised("permission denied for table device_enrolment"))
        assertEquals(CodeOutcome.Failed("Could not create a code. The device may already be set up."), repo().renewCode(DeviceRow("d9", "c1", "android", null, "pending", null, null, null), "Tobi"))
    }

    @Test
    fun `add device creates the code through the RPC`() {
        server.enqueue(ok("[]"))  // no device of this child and type is waiting to be set up
        server.enqueue(ok("""[{"device_id":"d9","code":"12345678","expires_at":"2027-03-09T18:30:00Z"}]"""))
        assertEquals(
            CodeOutcome.Ok(EnrolCode("d9", "android", "Tobi", "12345678", "2027-03-09T18:30:00Z")),
            repo().addDevice(ChildNameRow("c1", "Tobi"), "android"),
        )
        server.takeRequest()
        assertEquals("""{"p_child_id":"c1","p_platform":"android"}""", server.takeRequest().body!!.utf8())
        assertEquals(CodeOutcome.Failed("Choose Android or Windows."), repo().addDevice(ChildNameRow("c1", "Tobi"), "ipad"))
    }

    @Test
    fun `add device renews the code of the newest device of that child and type still waiting, instead of making another`() {
        server.enqueue(ok("""[{"id":"d5"}]"""))
        server.enqueue(ok("""[{"code":"87654321","expires_at":"2027-03-09T19:00:00Z"}]"""))
        assertEquals(
            CodeOutcome.Ok(EnrolCode("d5", "windows", "Tobi", "87654321", "2027-03-09T19:00:00Z")),
            repo().addDevice(ChildNameRow("c1", "Tobi"), "windows"),
        )
        val lookup = server.takeRequest().url.toString()
        for (part in listOf("child_id=eq.c1", "platform=eq.windows", "owner_status=eq.pending", "auth_user_id=is.null", "order=created_at.desc", "limit=1")) {
            assertTrue(part in lookup, part)
        }
        val renew = server.takeRequest()
        assertEquals("/rest/v1/rpc/renew_enrolment_code", renew.url.encodedPath)
        assertEquals("""{"p_device_id":"d5"}""", renew.body!!.utf8())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `add device makes a new code when the waiting device was linked in between`() {
        server.enqueue(ok("""[{"id":"d5"}]"""))
        server.enqueue(raised("device not found or already enrolled"))
        server.enqueue(ok("""[{"device_id":"d10","code":"11112222","expires_at":"2027-03-09T18:30:00Z"}]"""))
        assertEquals(
            CodeOutcome.Ok(EnrolCode("d10", "android", "Tobi", "11112222", "2027-03-09T18:30:00Z")),
            repo().addDevice(ChildNameRow("c1", "Tobi"), "android"),
        )
        server.takeRequest()
        assertEquals("/rest/v1/rpc/renew_enrolment_code", server.takeRequest().url.encodedPath)
        val create = server.takeRequest()
        assertEquals("/rest/v1/rpc/create_enrolment_code", create.url.encodedPath)
        assertEquals("""{"p_child_id":"c1","p_platform":"android"}""", create.body!!.utf8())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `add device still reports other refusals while renewing a waiting device`() {
        server.enqueue(ok("""[{"id":"d5"}]"""))
        server.enqueue(raised("not your child"))
        assertEquals(CodeOutcome.Failed("This child is not on your account. Sign out and in again."), repo().addDevice(ChildNameRow("c1", "Tobi"), "android"))
        assertEquals(2, server.requestCount)
    }

    private fun JsonObject.str(k: String) = (getValue(k) as JsonPrimitive).content
}
