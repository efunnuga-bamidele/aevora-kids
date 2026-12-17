package org.novrin.parent.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.novrin.parent.auth.Session
import org.novrin.parent.auth.SessionStore
import java.io.IOException

/**
 * A non-2xx answer. [errorCode] is Supabase Auth's error_code, such as over_email_send_rate_limit, or else PostgREST's code, such as 23505.
 * [serverMessage] is PostgREST's message (a database function's raised text, such as "not your child"): for mapping to plain words, never to show.
 */
class HttpException(val code: Int, val errorCode: String?, val serverMessage: String? = null) : IOException("HTTP $code${errorCode?.let { " ($it)" } ?: ""}")

/** No session, or Supabase refused to refresh it: the parent has to sign in again. */
class SignedOutException : IOException("signed out")

/**
 * Supabase Auth (email code), PostgREST reads and writes and RPCs with the parent's own session, the same calls the website makes
 * through supabase-js. Blocking: call from a background thread. Tokens and emails are never logged.
 */
class Supabase(
    baseUrl: String,
    private val key: String,
    private val http: OkHttpClient,
    private val store: SessionStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val base = baseUrl.trimEnd('/')
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonType = "application/json".toMediaType()
    private val lock = Any()
    private var cached: Session? = null
    private var loaded = false

    /** The stored session, or null when signed out. */
    fun session(): Session? = synchronized(lock) {
        if (!loaded) {
            cached = store.load()
            loaded = true
        }
        cached
    }

    /** Emails a sign-in code, creating the account if it is new, as the website's signInWithOtp does. */
    fun sendCode(email: String) {
        post("/auth/v1/otp", buildJsonObject { put("email", email); put("create_user", true) }, bearer = null)
    }

    /** Exchanges the emailed code for a session and keeps it. */
    fun verifyCode(email: String, code: String): Session {
        val body = post("/auth/v1/verify", buildJsonObject { put("type", "email"); put("email", email); put("token", code) }, bearer = null)
        return keep(body)
    }

    /** Forgets the session here; also tells Supabase to end it on this phone only (the website stays signed in). */
    fun signOut() {
        val s = synchronized(lock) {
            val s = session()
            store.clear()
            cached = null
            s
        } ?: return
        try {
            post("/auth/v1/logout?scope=local", JsonObject(emptyMap()), bearer = s.accessToken)
        } catch (_: IOException) {
            // Offline or already expired: the tokens are gone from this phone either way.
        }
    }

    /** GET a PostgREST path such as "/rest/v1/child?select=id". Refreshes the session first if it is about to end, and once more on a 401. */
    fun get(pathAndQuery: String): String = authed(pathAndQuery) { it.get() }

    /** POST (insert) to a PostgREST path; [prefer] is the Prefer header, such as "return=representation". */
    fun post(pathAndQuery: String, body: String, prefer: String? = null): String =
        authed(pathAndQuery, prefer) { it.post(body.toRequestBody(jsonType)) }

    /** PATCH (update) the rows a PostgREST path's filters match. */
    fun patch(pathAndQuery: String, body: String, prefer: String? = null): String =
        authed(pathAndQuery, prefer) { it.patch(body.toRequestBody(jsonType)) }

    /** DELETE the rows a PostgREST path's filters match. */
    fun delete(pathAndQuery: String, prefer: String? = null): String = authed(pathAndQuery, prefer) { it.delete() }

    /** Calls a database function, as supabase.rpc(name, args) does. */
    fun rpc(name: String, args: JsonObject): String = post("/rest/v1/rpc/$name", args.toString())

    /** Sends one request with the parent's session; on a 401 refreshes the session and sends it once more. */
    private fun authed(pathAndQuery: String, prefer: String? = null, method: (Request.Builder) -> Request.Builder): String {
        fun request() = method(Request.Builder().url(base + pathAndQuery)).apply { if (prefer != null) header("Prefer", prefer) }
        val s = freshSession()
        try {
            return send(request(), s.accessToken)
        } catch (e: HttpException) {
            if (e.code != 401) throw e
        }
        val renewed = refresh(s)
        return send(request(), renewed.accessToken)
    }

    private fun freshSession(): Session {
        val s = session() ?: throw SignedOutException()
        return if (s.expiresAt * 1000 - nowMs() < REFRESH_MARGIN_MS) refresh(s) else s
    }

    /**
     * Swaps [stale]'s refresh token for a new session, unless someone already did. Supabase rotates refresh tokens (each
     * works once), and the background requests check may have refreshed and saved first, so the stored session is
     * re-read under one lock for the whole process before refreshing.
     */
    private fun refresh(stale: Session): Session = synchronized(REFRESH_LOCK) {
        val current = reload() ?: throw SignedOutException()
        if (current.accessToken != stale.accessToken) return current
        val body = try {
            post("/auth/v1/token?grant_type=refresh_token", buildJsonObject { put("refresh_token", current.refreshToken) }, bearer = null)
        } catch (e: HttpException) {
            if (e.code == 400 || e.code == 401) {
                // Sign out only if the refused session is still the stored one; a newer one was saved meanwhile.
                val now = reload()
                if (now != null && now != current) return now
                synchronized(lock) {
                    store.clear()
                    cached = null
                }
                throw SignedOutException()
            }
            throw e
        }
        keep(body)
    }

    /** Reads the stored session again, as another instance in this process may have saved a newer one. */
    private fun reload(): Session? = synchronized(lock) {
        cached = store.load()
        loaded = true
        cached
    }

    private fun keep(body: String): Session {
        val o = json.parseToJsonElement(body).jsonObject
        val expiresAt = o["expires_at"]?.jsonPrimitive?.long
            ?: (nowMs() / 1000 + (o["expires_in"]?.jsonPrimitive?.long ?: 3600))
        val s = Session(
            accessToken = o.getValue("access_token").jsonPrimitive.content,
            refreshToken = o.getValue("refresh_token").jsonPrimitive.content,
            expiresAt = expiresAt,
            userId = o.getValue("user").jsonObject.getValue("id").jsonPrimitive.content,
        )
        synchronized(lock) {
            store.save(s)
            cached = s
            loaded = true
        }
        return s
    }

    private fun post(path: String, body: JsonObject, bearer: String?): String =
        send(Request.Builder().url(base + path).post(body.toString().toRequestBody(jsonType)), bearer)

    private fun send(builder: Request.Builder, bearer: String?): String {
        builder.header("apikey", key)
        if (bearer != null) builder.header("Authorization", "Bearer $bearer")
        http.newCall(builder.build()).execute().use { r ->
            val text = r.body.string()
            if (!r.isSuccessful) {
                val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                val code = runCatching { o?.let { it["error_code"] ?: it["code"] }?.jsonPrimitive?.content }.getOrNull()
                val message = runCatching { o?.get("message")?.jsonPrimitive?.content }.getOrNull()
                throw HttpException(r.code, code, message)
            }
            return text
        }
    }

    private companion object {
        /** Held across each refresh by every instance, so two never spend the same refresh token. */
        val REFRESH_LOCK = Any()

        /** Refresh a minute before the access token ends, so a request never starts with a dying token. */
        const val REFRESH_MARGIN_MS = 60_000L
    }
}
