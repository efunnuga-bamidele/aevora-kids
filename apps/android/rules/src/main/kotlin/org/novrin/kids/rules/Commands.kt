package org.novrin.kids.rules

import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeParseException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * A queued command (DEVICE_SYNC.md section 4). [payload] values must be String, Boolean or an integer
 * (Int or Long); anything else makes the command `bad_payload`.
 */
data class SignedCommand(
    val id: String,
    val deviceId: String,
    val kind: String,
    val payload: Map<String, Any?>,
    val signature: String,
)

enum class VerifyResult(val wire: String) {
    OK("ok"),
    BAD_SIGNATURE("bad_signature"),
    EXPIRED("expired"),
    UNKNOWN_KIND("unknown_kind"),
    BAD_PAYLOAD("bad_payload"),
}

/** Command signatures, DEVICE_SYNC.md section 4. Mirrors `verifyCommand` in shared/reference/rules.mjs. */
object Commands {
    val KINDS = setOf("lock", "unlock", "bedtime", "bonus", "data", "apply_rules", "status", "setup_mode", "release", "locate", "approve_install")
    private val EXPIRES = Regex("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z$")

    /** Canonical JSON: keys sorted, no whitespace, JSON.stringify escaping. Throws IllegalArgumentException for other value types. */
    fun canonicalPayload(payload: Map<String, Any?>): String =
        payload.keys.sorted().joinToString(",", "{", "}") { k ->
            val v = when (val value = payload[k]) {
                is String -> jsonString(value)
                is Boolean -> value.toString()
                is Int, is Long -> value.toString()
                else -> throw IllegalArgumentException("payload value for $k must be a string, integer or boolean")
            }
            jsonString(k) + ":" + v
        }

    fun message(cmd: SignedCommand): String =
        listOf("novrin-command-v1", cmd.id, cmd.deviceId, cmd.kind, canonicalPayload(cmd.payload)).joinToString("\n")

    /** Lowercase hex HMAC-SHA256 of [message]. */
    fun sign(key: ByteArray, cmd: SignedCommand): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(message(cmd).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    /** Device-side check against the device clock [nowIso] (ISO 8601 UTC). */
    fun verify(key: ByteArray, cmd: SignedCommand, nowIso: String): VerifyResult {
        val expected = try { hexBytes(sign(key, cmd))!! } catch (e: IllegalArgumentException) { return VerifyResult.BAD_PAYLOAD }
        val given = hexBytes(cmd.signature) ?: return VerifyResult.BAD_SIGNATURE
        // Constant time.
        if (!MessageDigest.isEqual(expected, given)) return VerifyResult.BAD_SIGNATURE
        if (cmd.kind !in KINDS) return VerifyResult.UNKNOWN_KIND
        val p = cmd.payload
        val expiresAt = (p["expires_at"] as? String)?.takeIf(EXPIRES::matches) ?: return VerifyResult.BAD_PAYLOAD
        val expires = instantOrNull(expiresAt) ?: return VerifyResult.BAD_PAYLOAD
        val now = instantOrNull(nowIso) ?: return VerifyResult.EXPIRED
        if (!now.isBefore(expires)) return VerifyResult.EXPIRED
        val extra = p.keys - "expires_at"
        val ok = when (cmd.kind) {
            "bedtime" -> extra == setOf("on") && p["on"] is Boolean
            "bonus" -> extra == setOf("minutes") && intIn(p["minutes"], 1..240)
            "setup_mode" -> extra == setOf("minutes") && intIn(p["minutes"], 0..240)
            "data" -> when (p["mode"]) {
                "on", "off" -> extra == setOf("mode")
                "add" -> extra == setOf("mode", "mb") && intIn(p["mb"], 1..2048)
                else -> false
            }
            "approve_install" -> (extra == setOf("app_name", "minutes") || extra == setOf("app_name", "minutes", "package")) &&
                intIn(p["minutes"], 1..240) && isAppName(p["app_name"]) && (p["package"] == null || isPackageName(p["package"]))
            // lock, unlock, status, apply_rules, release, locate: `expires_at` only.
            else -> extra.isEmpty()
        }
        return if (ok) VerifyResult.OK else VerifyResult.BAD_PAYLOAD
    }

    /** The app the child named: 1-100 characters, not blank, no control characters. Also checks a child's ask. */
    fun isAppName(v: Any?): Boolean =
        v is String && v.length in 1..100 && v.isNotBlank() && v.none { it < ' ' || it == '\u007f' }

    private val PACKAGE = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

    /** An Android package name as `approve_install` accepts it. Also checks a child's ask. */
    fun isPackageName(v: Any?): Boolean = v is String && v.length <= 255 && PACKAGE.matches(v)

    private fun intIn(v: Any?, range: IntRange): Boolean = when (v) {
        is Int -> v in range
        is Long -> v in range.first.toLong()..range.last.toLong()
        else -> false
    }

    private fun instantOrNull(s: String): Instant? = try { Instant.parse(s) } catch (e: DateTimeParseException) { null }

    private fun hexBytes(s: String): ByteArray? {
        if (s.length % 2 != 0 || s.any { Character.digit(it, 16) < 0 }) return null
        return ByteArray(s.length / 2) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }

    /** As JavaScript JSON.stringify: escapes quote, backslash, control characters and lone surrogates. */
    private fun jsonString(s: String): String {
        val b = StringBuilder("\"")
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> b.append("\\\"")
                c == '\\' -> b.append("\\\\")
                c == '\b' -> b.append("\\b")
                c == '\u000c' -> b.append("\\f")
                c == '\n' -> b.append("\\n")
                c == '\r' -> b.append("\\r")
                c == '\t' -> b.append("\\t")
                c < ' ' -> b.append("\\u%04x".format(c.code))
                c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> { b.append(c).append(s[i + 1]); i++ }
                c.isSurrogate() -> b.append("\\u%04x".format(c.code))
                else -> b.append(c)
            }
            i++
        }
        return b.append('"').toString()
    }
}
