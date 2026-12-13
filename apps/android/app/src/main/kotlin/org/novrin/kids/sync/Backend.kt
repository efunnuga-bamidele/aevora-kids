package org.novrin.kids.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.novrin.kids.store.Settings
import java.io.IOException

/** A non-2xx answer from Supabase. */
class HttpStatusException(val code: Int, val body: String) : IOException("HTTP $code")

/**
 * The device could not get a session (refresh and password sign-in both refused, or 401 again after renewing).
 * Not an [HttpStatusException]: it ends the sync cycle, so no step mistakes it for its own endpoint's answer.
 */
class AuthException(val code: Int) : IOException("auth HTTP $code")

/**
 * Supabase calls for a device (DEVICE_SYNC.md sections 1 to 3). Every request carries the publishable key;
 * REST calls also carry the device session, refreshed or re-created from the stored password as needed.
 */
class Backend(
    private val baseUrl: String,
    private val publishableKey: String,
    private val http: HttpClient,
    private val clock: Clock,
    private val settings: Settings,
) {
    private fun headers(token: String? = null) = buildMap {
        put("apikey", publishableKey)
        put("Content-Type", "application/json")
        put("Accept", "application/json")
        if (token != null) put("Authorization", "Bearer $token")
    }

    /** POST functions/v1/enrol-device. Returns the HTTP response; the caller interprets it. */
    fun enrol(code: String, model: String): HttpResponse {
        val body = buildJsonObject { put("code", code); put("platform", "android"); put("model", model) }
        return http.send(HttpRequest("POST", "$baseUrl/functions/v1/enrol-device", headers(), body.toString()))
    }

    /**
     * Authenticated REST call; on 401 the session is renewed once and the call repeated.
     * Throws [AuthException] if no session can be had, [HttpStatusException] on another non-2xx.
     */
    fun rest(method: String, path: String, body: String? = null, extraHeaders: Map<String, String> = emptyMap()): String {
        var r = http.send(HttpRequest(method, baseUrl + path, headers(token()) + extraHeaders, body))
        if (r.code == 401) {
            settings.accessToken = null
            r = http.send(HttpRequest(method, baseUrl + path, headers(token()) + extraHeaders, body))
            if (r.code == 401) throw AuthException(r.code)
        }
        if (r.code !in 200..299) throw HttpStatusException(r.code, r.body)
        return r.body
    }

    /** A valid access token: the stored one, a refreshed one, or a new password sign-in. */
    private fun token(): String {
        val now = clock.nowMillis()
        settings.accessToken?.let { if (settings.accessTokenExpiresAt - now > REFRESH_MARGIN_MS) return it }
        settings.refreshToken?.let { rt ->
            val r = http.send(HttpRequest("POST", "$baseUrl/auth/v1/token?grant_type=refresh_token", headers(),
                buildJsonObject { put("refresh_token", rt) }.toString()))
            if (r.code in 200..299) return storeSession(r.body)
        }
        val email = settings.deviceEmail ?: throw IllegalStateException("not enrolled")
        val password = settings.devicePassword ?: throw IllegalStateException("not enrolled")
        val r = http.send(HttpRequest("POST", "$baseUrl/auth/v1/token?grant_type=password", headers(),
            buildJsonObject { put("email", email); put("password", password) }.toString()))
        if (r.code !in 200..299) throw AuthException(r.code)
        return storeSession(r.body)
    }

    private fun storeSession(json: String): String {
        val o = Json.parseToJsonElement(json).jsonObject
        val access = o.getValue("access_token").jsonPrimitive.content
        settings.accessToken = access
        settings.refreshToken = o["refresh_token"]?.jsonPrimitive?.content
        val expiresIn = o["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600L
        settings.accessTokenExpiresAt = clock.nowMillis() + expiresIn * 1000
        return access
    }

    companion object {
        const val REFRESH_MARGIN_MS = 60_000L
    }
}

/** Payload values as [org.novrin.kids.rules.Commands] expects: String, Boolean, Long; integral numbers as Long (like JavaScript). */
internal fun payloadValue(e: JsonElement): Any? {
    val p = e as? JsonPrimitive ?: return e
    if (p.isString) return p.content
    p.booleanOrNull?.let { return it }
    p.longOrNull?.let { return it }
    val d = p.doubleOrNull ?: return p
    return if (d == Math.rint(d) && Math.abs(d) <= 9.007199254740991E15) d.toLong() else d
}

/** `id` and `device_id` format (DEVICE_SYNC.md section 4). */
internal val LOWERCASE_UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

internal fun JsonObject.str(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
