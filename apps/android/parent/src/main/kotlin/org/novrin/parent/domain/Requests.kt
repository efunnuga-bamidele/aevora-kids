package org.novrin.parent.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** Ported from the website's lib/requests.ts and the notices its Requests page shows; keep the two in step. */
object Requests {
    const val DEFAULT_BONUS_MINUTES = 30
    const val DEFAULT_BONUS_MB = 50

    /** How long an approved install stays open on the phone, in minutes. */
    const val INSTALL_MINUTES = 60

    /** The device command an approval sends: kind and its inputs as DeviceCommands.buildPayload reads them. */
    data class Command(val kind: String, val input: Map<String, String>)

    private fun str(d: JsonObject?, key: String): String? =
        (d?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * The child's app name as the phone accepts it, as the website's appName (lib/requests.ts): control characters become
     * spaces, trimmed, at most 100 UTF-16 units without splitting a surrogate pair. Null when nothing is left.
     */
    fun appName(d: JsonObject?): String? {
        val raw = (d?.get("app_name") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        var s = raw.map { if (it < ' ' || it == '\u007f') ' ' else it }.joinToString("").trim()
        if (s.length > 100) s = s.substring(0, if (s[99].isHighSurrogate()) 99 else 100).trim()
        return s.ifEmpty { null }
    }

    private fun int(d: JsonObject?, key: String): Long? {
        val p = d?.get(key) as? JsonPrimitive ?: return null
        if (p.isString) return p.content.takeIf { Regex("^\\d+$").matches(it) }?.toLongOrNull()
        return p.longOrNull ?: p.contentOrNull?.toDoubleOrNull()?.takeIf { it == Math.rint(it) }?.toLong()
    }

    /**
     * more_time sends `bonus` (detail.minutes, default 30, kept to 1-240); more_data sends `data add` (detail.mb, default 50,
     * 1-2048); install_app sends `approve_install` for [INSTALL_MINUTES] with detail.app_name, and detail.package only when it
     * is a valid package name. An install_app without a name the phone would accept sends nothing.
     */
    fun approvalCommand(kind: String, detail: JsonObject?): Command? = when (kind) {
        "more_time" -> Command("bonus", mapOf("minutes" to (int(detail, "minutes") ?: DEFAULT_BONUS_MINUTES.toLong()).coerceIn(1, 240).toString()))
        "more_data" -> Command("data", mapOf("mode" to "add", "mb" to (int(detail, "mb") ?: DEFAULT_BONUS_MB.toLong()).coerceIn(1, 2048).toString()))
        "install_app" -> appName(detail)?.takeIf { DeviceCommands.isAppName(it) }?.let { name ->
            val pkg = str(detail, "package")?.takeIf { DeviceCommands.isPackageName(it) }
            Command("approve_install", mapOf("app_name" to name, "minutes" to INSTALL_MINUTES.toString()) + (pkg?.let { mapOf("package" to it) } ?: emptyMap()))
        }
        else -> null
    }

    /** Only Android phones act on this kind (a Windows device refuses a kind it does not know). */
    fun androidOnly(cmd: Command) = cmd.kind == "approve_install"

    /**
     * detail.sent_to: ids of the devices that already got this request's command on an approval that partly failed,
     * so trying again sends only to the rest. Never part of [describeDetail] or [approvalCommand].
     */
    const val SENT_TO = "sent_to"

    fun sentTo(detail: JsonObject?): List<String> =
        (detail?.get(SENT_TO) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()

    /** The request's detail in plain words, e.g. "30 minutes · “I finished my maths”". */
    fun describeDetail(kind: String, detail: JsonObject?): String {
        val parts = mutableListOf<String>()
        approvalCommand(kind, detail)?.takeUnless { androidOnly(it) }?.input?.let { i ->
            i["minutes"]?.let { parts += "$it minutes" }
            i["mb"]?.let { parts += "$it MB" }
        }
        (str(detail, "app_name") ?: str(detail, "app"))?.let { parts += it }
        (str(detail, "topic_title") ?: str(detail, "topic"))?.let { parts += it }
        (str(detail, "contact") ?: str(detail, "to"))?.let { parts += "to $it" }
        (str(detail, "reason") ?: str(detail, "message") ?: str(detail, "note"))?.let { parts += "“$it”" }
        return parts.joinToString(" · ")
    }

    // The website's notices (lib/notices.ts) for the Requests page.
    const val APPROVED = "Approved."
    const val NOTHING_TO_SEND = "Approved, but there was nothing to send to the phone."
    const val DENIED = "Denied."
    const val ALREADY = "That request was already decided."
    const val SEND_FAILED = "Could not send the extra time or data to the devices, so the request is still waiting. Please try again."
    const val SEND_FAILED_INSTALL = "Could not send the approval to the phone, so the request is still waiting. Please try again."
    const val NO_PHONE = "Approved, but there is no phone to send it to: this child has no Android phone set up with Novrin."
    const val ERROR = "Something went wrong. Nothing was changed; please try again."
}
