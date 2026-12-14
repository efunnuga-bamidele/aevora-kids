package org.novrin.parent.data

import kotlinx.serialization.json.Json
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.novrin.parent.auth.AesGcmCipher
import org.novrin.parent.auth.EncryptedFileSessionStore
import org.novrin.parent.auth.Session
import org.novrin.parent.domain.ChildForm
import java.io.File
import java.time.Instant
import javax.crypto.KeyGenerator

class ChildrenRepositoryTest {
    @TempDir lateinit var dir: File
    private val server = MockWebServer()
    private val now = Instant.parse("2027-03-09T18:00:00Z").toEpochMilli()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private lateinit var store: EncryptedFileSessionStore
    private val childId = "123e4567-e89b-12d3-a456-426614174000"
    private val input = ChildForm.Input("Tolu", 2014, "senior", "JSS1", listOf("mth1", "eng1", "crs1"))

    private fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()
    private fun repo() = ChildrenRepository(Supabase(server.url("/").toString(), "pub-key", OkHttpClient(), store) { now }, JsonCache(File(dir, "cache"))) { now }

    @BeforeEach fun start() {
        server.start()
        store = EncryptedFileSessionStore(File(dir, "session.bin"), AesGcmCipher { key })
        store.save(Session("access", "refresh", now / 1000 + 3600, "user-1"))
    }

    @AfterEach fun stop() = server.close()

    @Test fun `add child calls add_child with exactly the website's arguments and returns the new id`() {
        server.enqueue(ok("\"$childId\""))
        assertEquals(SaveOutcome.Saved(childId), repo().add(input))
        val r = server.takeRequest()
        assertEquals("/rest/v1/rpc/add_child", r.url.encodedPath)
        assertEquals(
            Json.parseToJsonElement(
                """{"p_name":"Tolu","p_birth_year":2014,"p_profile":"senior","p_class_level":"JSS1","p_session":"2026/2027","p_subject_ids":["mth1","eng1","crs1"]}""",
            ),
            Json.parseToJsonElement(r.body!!.utf8()),
        )
    }

    @Test fun `edit child calls update_child with the child's id, a null birth year when none is given, and the website's arguments`() {
        server.enqueue(ok(""))
        assertEquals(SaveOutcome.Saved(), repo().update(childId, input.copy(birthYear = null, subjectIds = emptyList())))
        val r = server.takeRequest()
        assertEquals("/rest/v1/rpc/update_child", r.url.encodedPath)
        assertEquals(
            Json.parseToJsonElement(
                """{"p_child_id":"$childId","p_name":"Tolu","p_birth_year":null,"p_profile":"senior","p_class_level":"JSS1","p_session":"2026/2027","p_subject_ids":[]}""",
            ),
            Json.parseToJsonElement(r.body!!.utf8()),
        )
    }

    @Test fun `a refused save is said in the website's words and nothing is sent for a bad id`() {
        server.enqueue(MockResponse.Builder().code(400).body("{}").build())
        assertEquals(SaveOutcome.Failed("Could not add the child. Nothing was saved; please try again."), repo().add(input))
        server.enqueue(MockResponse.Builder().code(400).body("{}").build())
        assertEquals(SaveOutcome.Failed("Could not save the changes. Nothing was changed; please try again."), repo().update(childId, input))
        assertEquals(SaveOutcome.Failed("Could not save the changes. Please try again."), repo().update("not-a-uuid", input))
        assertEquals(2, server.requestCount)
    }

    @Test fun `the list counts each child's devices and shows the cached list when offline`() {
        server.enqueue(ok("""[{"id":"c1","name":"Tolu","birth_year":2014,"profile_type":"senior","current_class_level":"JSS1"}]"""))
        server.enqueue(ok("""[{"code":"JSS1","name":"JSS 1"}]"""))
        server.enqueue(ok("""[{"child_id":"c1"},{"child_id":"c1"}]"""))
        val fresh = repo().list()
        assertEquals(mapOf("c1" to 2), fresh.deviceCounts)
        assertEquals("JSS 1", fresh.levelNames["JSS1"])
        server.close()
        val cached = repo().list()
        assertEquals(fresh.copy(fromCache = true), cached)
    }
}
