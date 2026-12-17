package org.novrin.parent.domain

import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Ported from the website's lib/commands.ts (buildPayload), lib/devices.ts (smsBody, describeCommand, locationText,
 * mapUrl, formatEnrolCode, countdown) and lib/auto-refresh.ts. Keep the two in step; the tests mirror the website's.
 */
object DeviceCommands {
    /** How long a device will accept a command after the parent sends it. */
    const val COMMAND_TTL_MS = 24 * 60 * 60 * 1000L

    sealed interface Built {
        data class Ok(val payload: Map<String, Any>) : Built
        data class Error(val message: String) : Built
    }

    val KINDS = setOf("lock", "unlock", "bedtime", "bonus", "data", "apply_rules", "status", "setup_mode", "release", "locate", "approve_install")

    /** UTC time as YYYY-MM-DDTHH:MM:SSZ (no milliseconds), the only form devices accept for expires_at. */
    fun formatExpiry(at: Instant): String = at.truncatedTo(ChronoUnit.SECONDS).toString()

    private fun int(s: String?): Int? = s?.trim()?.takeIf { Regex("^\\d{1,6}$").matches(it) }?.toInt()

    /** An app name the phone accepts (apps/android/rules Commands.verify): 1-100 characters, not blank, no control characters. */
    fun isAppName(s: String): Boolean = s.length in 1..100 && s.isNotBlank() && s.none { it < ' ' || it == '\u007f' }

    private val PACKAGE = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

    /** An Android package name the phone accepts, e.g. "com.duolingo". */
    fun isPackageName(s: String): Boolean = s.length <= 255 && PACKAGE.matches(s)

    /**
     * The payload for a command from the parent's choices, with expires_at = now + 24 h. Inputs: bedtime `on`
     * ("true"|"false"); bonus `minutes` (1-240); data `mode` (on|off|add) and `mb` (1-2048, add only); setup_mode
     * `minutes` (0-240); approve_install `app_name` ([isAppName]), `minutes` (1-240) and optional `package` ([isPackageName]),
     * Android phones only. The other kinds carry only expires_at (release must carry no other key, or the phone refuses it).
     */
    fun buildPayload(kind: String, input: Map<String, String>, now: Instant): Built {
        if (kind !in KINDS) return Built.Error("Unknown command.")
        val expiresAt = formatExpiry(now.plusMillis(COMMAND_TTL_MS))
        return when (kind) {
            "bedtime" -> when (input["on"]) {
                "true", "false" -> Built.Ok(mapOf("on" to (input["on"] == "true"), "expires_at" to expiresAt))
                else -> Built.Error("Choose bedtime on or off.")
            }
            "bonus" -> int(input["minutes"])?.takeIf { it in 1..240 }
                ?.let { Built.Ok(mapOf("minutes" to it, "expires_at" to expiresAt)) }
                ?: Built.Error("Bonus time must be 1 to 240 minutes.")
            "setup_mode" -> int(input["minutes"])?.takeIf { it in 0..240 }
                ?.let { Built.Ok(mapOf("minutes" to it, "expires_at" to expiresAt)) }
                ?: Built.Error("Setup mode must be 0 to 240 minutes.")
            "data" -> when (val mode = input["mode"]) {
                "on", "off" -> Built.Ok(mapOf("mode" to mode, "expires_at" to expiresAt))
                "add" -> int(input["mb"])?.takeIf { it in 1..2048 }
                    ?.let { Built.Ok(mapOf("mode" to "add", "mb" to it, "expires_at" to expiresAt)) }
                    ?: Built.Error("Extra data must be 1 to 2048 MB.")
                else -> Built.Error("Choose data on, off or add.")
            }
            "approve_install" -> {
                val name = input["app_name"]?.takeIf { isAppName(it) } ?: return Built.Error("The app's name is missing or too long.")
                val minutes = int(input["minutes"])?.takeIf { it in 1..240 } ?: return Built.Error("Install time must be 1 to 240 minutes.")
                val pkg = input["package"]
                if (pkg != null && !isPackageName(pkg)) return Built.Error("That is not an Android app package name.")
                Built.Ok(mapOf("app_name" to name, "minutes" to minutes) + (pkg?.let { mapOf("package" to it) } ?: emptyMap()) + ("expires_at" to expiresAt))
            }
            else -> Built.Ok(mapOf("expires_at" to expiresAt))
        }
    }

    /** Bytes of a PostgREST bytea value, which arrives as "\x<hex>". */
    fun byteaToBytes(value: String): ByteArray {
        val m = Regex("^\\\\x((?:[0-9a-fA-F]{2})*)$").matchEntire(value) ?: throw IllegalArgumentException("not a bytea hex string")
        return m.groupValues[1].chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    /** SMS commands the parent can pick (docs/specs/SHARED_RULES.md section 1), with their labels. */
    val SMS_CHOICES = linkedMapOf(
        "LOCK" to "Lock", "UNLOCK" to "Unlock", "BEDTIME" to "Bedtime", "BONUS" to "Bonus minutes",
        "DATA_ADD" to "Add data (MB)", "DATA_ON" to "Data on", "DATA_OFF" to "Data off", "STATUS" to "Status",
    )

    sealed interface Sms {
        data class Ok(val body: String) : Sms
        data class Error(val message: String) : Sms
    }

    /** The SMS words between "NOVRIN" and the code, e.g. "BONUS 30" or "DATA +50". */
    fun smsBody(choice: String, amount: String): Sms {
        val n = amount.trim().takeIf { Regex("^\\d{1,6}$").matches(it) }?.toInt()
        return when (choice) {
            "LOCK", "UNLOCK", "BEDTIME", "STATUS" -> Sms.Ok(choice)
            "DATA_ON" -> Sms.Ok("DATA ON")
            "DATA_OFF" -> Sms.Ok("DATA OFF")
            "BONUS" -> if (n != null && n in 1..240) Sms.Ok("BONUS $n") else Sms.Error("Bonus time must be 1 to 240 minutes.")
            "DATA_ADD" -> if (n != null && n in 1..2048) Sms.Ok("DATA +$n") else Sms.Error("Extra data must be 1 to 2048 MB.")
            else -> Sms.Error("Choose a command.")
        }
    }

    /** The full text message: "NOVRIN <body> <code>". */
    fun smsText(body: String, code: String) = "NOVRIN $body $code"

    /** Short description of a command for the history list. */
    fun describe(kind: String, payload: Map<String, Any?>): String = when (kind) {
        "lock" -> "Lock"
        "unlock" -> "Unlock"
        "bedtime" -> if (payload["on"] == true) "Bedtime on" else "Bedtime off"
        "bonus" -> "Bonus ${payload["minutes"]} min"
        "data" -> when (payload["mode"]) {
            "add" -> "Add ${payload["mb"]} MB data"
            "on" -> "Data on"
            else -> "Data off"
        }
        "apply_rules" -> "Refresh rules"
        "status" -> "Ask for status"
        "setup_mode" -> if (payload["minutes"] == 0L || payload["minutes"] == 0) "End setup mode" else "Setup mode ${payload["minutes"]} min"
        "release" -> "Removed Novrin"
        "locate" -> "Locate"
        "approve_install" -> "Allow one app install (asked for: ${payload["app_name"]})"
        else -> kind
    }

    /** History status labels, as on the website's device page. */
    val COMMAND_STATUS = mapOf(
        "queued" to Devices.Health(Devices.Tone.WARN, "Waiting"),
        "delivered" to Devices.Health(Devices.Tone.OK, "Delivered"),
        "done" to Devices.Health(Devices.Tone.OK, "Done"),
        "failed" to Devices.Health(Devices.Tone.DANGER, "Failed"),
    )

    fun commandStatus(status: String) = COMMAND_STATUS[status] ?: Devices.Health(Devices.Tone.MUTED, status)

    /** A command still on its way to the device (not yet done or failed). */
    fun isWaiting(status: String) = status == "queued" || status == "delivered"

    /** How often a device page re-reads its data: every 4 s while a command waits, else every 30 s. */
    fun refreshDelayMs(waiting: Boolean) = if (waiting) 4_000L else 30_000L

    /** "Last seen here 5 min ago (within 30 m)"; no bracket when accuracy is unknown. */
    fun locationText(at: String, accuracyM: Double?, nowMs: Long): String {
        val within = accuracyM?.let { " (within ${maxOf(1L, Math.round(it))} m)" } ?: ""
        return "Last seen here ${Devices.relativeTime(at, nowMs)}$within"
    }

    /** OpenStreetMap with a pin at the point, zoomed to street level. */
    fun mapUrl(lat: Double, lng: Double): String {
        val la = jsNumber(lat)
        val ln = jsNumber(lng)
        return "https://www.openstreetmap.org/?mlat=$la&mlon=$ln#map=17/$la/$ln"
    }

    /** A number as JavaScript prints it for the values a location has ("6.5", "3", not "3.0"). */
    private fun jsNumber(d: Double) = if (d == Math.rint(d) && !d.isInfinite()) d.toLong().toString() else d.toString()

    /** "12345678" -> "1234 5678". */
    fun formatEnrolCode(code: String) = if (code.length == 8) "${code.take(4)} ${code.drop(4)}" else code

    /** "mm:ss" left until expiry, or null once expired. */
    fun countdown(expiresAtMs: Long, nowMs: Long): String? {
        val left = expiresAtMs - nowMs
        if (left <= 0) return null
        val s = (left + 999) / 1000
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }
}
