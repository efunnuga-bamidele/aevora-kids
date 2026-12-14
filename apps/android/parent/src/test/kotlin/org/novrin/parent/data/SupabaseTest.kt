package org.novrin.parent.data

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.novrin.parent.auth.AesGcmCipher
import org.novrin.parent.auth.EncryptedFileSessionStore
import org.novrin.parent.auth.Session
import org.novrin.parent.auth.SessionStore
import org.novrin.parent.auth.SignIn
import java.io.File
import java.security.KeyStoreException
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.KeyGenerator

class SupabaseTest {
    @TempDir lateinit var dir: File
    private val server = MockWebServer()
    private val now = 1_800_000_000_000L
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private lateinit var store: EncryptedFileSessionStore

    private fun session(access: String, refresh: String, expiresIn: Long = 3600) =
        """{"access_token":"$access","refresh_token":"$refresh","expires_in":$expiresIn,"expires_at":${now / 1000 + expiresIn},"user":{"id":"user-1"}}"""

    private fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()
    private fun status(code: Int, body: String = "{}") = MockResponse.Builder().code(code).body(body).build()
    private fun client() = Supabase(server.url("/").toString(), "pub-key", OkHttpClient(), store) { now }

    @BeforeEach fun start() {
        server.start()
        store = EncryptedFileSessionStore(File(dir, "session.bin"), AesGcmCipher { key })
    }

    @AfterEach fun stop() = server.close()

    @Test
    fun `sign-in sends the website's otp and verify requests and keeps the session encrypted`() {
        server.enqueue(ok("{}"))
        server.enqueue(ok(session("access-secret", "refresh-secret")))
        val signIn = SignIn(client())

        assertEquals(SignIn.Result.Sent("ada@example.com"), signIn.sendCode("  Ada@Example.com "))
        assertEquals(SignIn.Result.SignedIn, signIn.verify("ada@example.com", "123 456"))

        val otp = server.takeRequest()
        assertEquals("POST", otp.method)
        assertEquals("/auth/v1/otp", otp.url.encodedPath)
        assertEquals("pub-key", otp.headers["apikey"])
        assertEquals("""{"email":"ada@example.com","create_user":true}""", otp.body!!.utf8())
        val verify = server.takeRequest()
        assertEquals("/auth/v1/verify", verify.url.encodedPath)
        assertEquals("""{"type":"email","email":"ada@example.com","token":"123456"}""", verify.body!!.utf8())

        val onDisk = File(dir, "session.bin").readBytes().decodeToString(throwOnInvalidSequence = false)
        assertFalse(onDisk.contains("access-secret") || onDisk.contains("refresh-secret"), "tokens stored in plain text")
        assertEquals(Session("access-secret", "refresh-secret", now / 1000 + 3600, "user-1"), store.load())
    }

    @Test
    fun `bad input is refused before any request, with the website's wording`() {
        val signIn = SignIn(client())
        assertEquals(SignIn.Result.Error("Enter a valid email address."), signIn.sendCode("not-an-email"))
        assertEquals(SignIn.Result.Error("Enter the 6 digits from the email."), signIn.verify("ada@example.com", "12345"))
        server.enqueue(status(429, """{"error_code":"over_email_send_rate_limit"}"""))
        assertTrue((signIn.sendCode("ada@example.com") as SignIn.Result.Error).message.startsWith("Too many sign-in emails"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a 401 refreshes the session and retries the request once`() {
        store.save(Session("old-access", "old-refresh", now / 1000 + 3600, "user-1"))
        server.enqueue(status(401, """{"code":"PGRST303","message":"JWT expired"}"""))
        server.enqueue(ok(session("new-access", "new-refresh")))
        server.enqueue(ok("""[{"id":"c1"}]"""))

        assertEquals("""[{"id":"c1"}]""", client().get("/rest/v1/child?select=id"))

        assertEquals("Bearer old-access", server.takeRequest().headers["Authorization"])
        val refresh = server.takeRequest()
        assertEquals("/auth/v1/token", refresh.url.encodedPath)
        assertEquals("refresh_token", refresh.url.queryParameter("grant_type"))
        assertEquals("""{"refresh_token":"old-refresh"}""", refresh.body!!.utf8())
        assertEquals("Bearer new-access", server.takeRequest().headers["Authorization"])
        assertEquals("new-refresh", store.load()?.refreshToken)
    }

    @Test
    fun `a second 401 is not retried again`() {
        store.save(Session("old-access", "old-refresh", now / 1000 + 3600, "user-1"))
        server.enqueue(status(401))
        server.enqueue(ok(session("new-access", "new-refresh")))
        server.enqueue(status(401))
        assertEquals(401, assertThrows(HttpException::class.java) { client().get("/rest/v1/child") }.code)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `a session about to end is refreshed before the request, and a refused refresh signs out`() {
        store.save(Session("old-access", "old-refresh", now / 1000 + 30, "user-1"))
        server.enqueue(status(400, """{"error_code":"refresh_token_not_found"}"""))
        assertThrows(SignedOutException::class.java) { client().get("/rest/v1/child") }
        assertEquals("/auth/v1/token", server.takeRequest().url.encodedPath)
        assertNull(store.load())
    }

    @Test
    fun `sign-out forgets the session and ends it on this phone only`() {
        store.save(Session("old-access", "old-refresh", now / 1000 + 3600, "user-1"))
        server.enqueue(status(204, ""))
        client().signOut()
        val r = server.takeRequest()
        assertEquals("/auth/v1/logout", r.url.encodedPath)
        assertEquals("local", r.url.queryParameter("scope"))
        assertNull(store.load())
    }

    @Test
    fun `Home shows the last data with its age when offline`() {
        store.save(Session("access", "refresh", now / 1000 + 3600, "user-1"))
        val cache = JsonCache(File(dir, "cache"))
        var clock = now
        val repo = HomeRepository(Supabase(server.url("/").toString(), "pub-key", OkHttpClient(), store) { clock }, cache) { clock }
        server.enqueue(ok("""[{"id":"p1","family_id":"f1","name":"Ada Obi"}]"""))
        server.enqueue(ok("""[{"id":"c1","name":"Tobi","profile_type":"senior","current_class_level":"JSS1"}]"""))
        server.enqueue(ok("""[{"code":"JSS1","name":"JSS 1"}]"""))
        server.enqueue(ok("""[{"id":"d1","child_id":"c1","platform":"android","model":"Tecno","owner_status":"active","last_seen":null,"battery":50,"protected":true},{"id":"d2","child_id":"c1","platform":"android","owner_status":"active"}]"""))
        server.enqueue(ok("""[{"id":"r1","child_id":"c1","kind":"more_time"}]"""))
        server.enqueue(ok("""[{"device_id":"d2"}]"""))

        val fresh = repo.load() as HomeData.Family
        assertFalse(fresh.fromCache)
        assertEquals("Ada", fresh.firstName)
        assertEquals(listOf("d1"), fresh.devices.map { it.id })
        assertTrue(server.takeRequest().url.toString().contains("auth_user_id=eq.user-1"))

        server.close()
        clock = now + 5 * 60_000
        val cached = repo.load() as HomeData.Family
        assertTrue(cached.fromCache)
        assertEquals(now, cached.fetchedAtMs)
        assertEquals(fresh.copy(fromCache = true), cached)
        assertEquals("5 min ago", org.novrin.parent.domain.Devices.ago(cached.fetchedAtMs, clock))
    }

    @Test
    fun `offline with nothing cached is an error`() {
        store.save(Session("access", "refresh", now / 1000 + 3600, "user-1"))
        server.close()
        val repo = HomeRepository(client(), JsonCache(File(dir, "cache"))) { now }
        assertThrows(java.io.IOException::class.java) { repo.load() }
    }

    @Test
    fun `an instance holding a session another instance refreshed uses the saved one instead of signing out`() {
        store.save(Session("a1", "r1", now / 1000 + 3600, "user-1"))
        val refreshed = AtomicBoolean()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                // Refresh tokens work once: r1 gives a2/r2 the first time only.
                request.url.encodedPath == "/auth/v1/token" ->
                    if (request.body!!.utf8().contains("\"r1\"") && refreshed.compareAndSet(false, true)) ok(session("a2", "r2"))
                    else status(400, """{"error_code":"refresh_token_already_used"}""")
                request.headers["Authorization"] == "Bearer a2" -> ok("[]")
                else -> status(401)
            }
        }
        val worker = client()
        val screens = client()
        assertEquals("a1", screens.session()?.accessToken)

        assertEquals("[]", worker.get("/rest/v1/child?select=id"))
        val result = runCatching { screens.get("/rest/v1/child?select=id") }

        assertEquals("[]", result.getOrNull(), "the second instance should use the saved session: $result")
        assertEquals("r2", store.load()?.refreshToken, "the saved session must not be cleared")
    }

    @Test
    fun `a sign-in that cannot be kept on this phone is a message, not a crash`() {
        server.enqueue(ok(session("access-secret", "refresh-secret")))
        val failing = object : SessionStore {
            override fun load(): Session? = null
            override fun save(session: Session) = throw KeyStoreException("keystore unavailable")
            override fun clear() {}
        }
        val signIn = SignIn(Supabase(server.url("/").toString(), "pub-key", OkHttpClient(), failing) { now })
        assertEquals(SignIn.Result.Error(SignIn.NOT_KEPT), signIn.verify("ada@example.com", "123456"))
    }
}
