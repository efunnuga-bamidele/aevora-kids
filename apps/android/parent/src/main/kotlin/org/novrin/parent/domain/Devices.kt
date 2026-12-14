package org.novrin.parent.domain

import java.time.Instant

/** Ported from the website's lib/devices.ts and lib/requests.ts; keep the two in step (tests mirror its tests). */
object Devices {
    val PLATFORM_LABELS = mapOf("android" to "Android phone", "windows" to "Windows laptop", "ipad" to "iPad")
    val STATUS_LABELS = mapOf("pending" to "Waiting to be set up", "active" to "Active", "lost" to "Lost", "retired" to "Retired")
    val REQUEST_KIND_LABELS = mapOf(
        "more_time" to "More screen time",
        "install_app" to "Install an app",
        "skip_topic" to "Skip a topic",
        "more_data" to "More mobile data",
        "reply_whatsapp" to "Reply on WhatsApp",
    )

    fun kindLabel(kind: String) = REQUEST_KIND_LABELS[kind] ?: kind

    enum class Tone { OK, WARN, DANGER, MUTED }

    data class Health(val tone: Tone, val label: String)

    data class Note(val ok: Boolean, val text: String)

    private const val DAY_MS = 86_400_000L

    private fun parse(iso: String): Long = Instant.parse(iso).toEpochMilli()

    /** "just now", "5 min ago", "3 h ago", "2 days ago", or "never". */
    fun relativeTime(iso: String?, nowMs: Long): String = if (iso == null) "never" else ago(parse(iso), nowMs)

    /** The same wording for a time already in milliseconds, such as when data was last fetched. */
    fun ago(thenMs: Long, nowMs: Long): String {
        val s = maxOf(0L, (nowMs - thenMs) / 1000)
        if (s < 60) return "just now"
        if (s < 3600) return "${s / 60} min ago"
        if (s < 86400) return "${s / 3600} h ago"
        val d = s / 86400
        return if (d == 1L) "1 day ago" else "$d days ago"
    }

    /** A one-word health line for a device at a glance: its status, and for an active device whether it checked in during the last day. */
    fun health(ownerStatus: String, lastSeen: String?, released: Boolean, nowMs: Long): Health = when {
        ownerStatus == "retired" -> Health(Tone.MUTED, "Retired")
        released -> Health(Tone.MUTED, "Removed")
        ownerStatus == "lost" -> Health(Tone.DANGER, "Lost")
        ownerStatus != "active" -> Health(Tone.WARN, STATUS_LABELS[ownerStatus] ?: ownerStatus)
        lastSeen == null -> Health(Tone.WARN, "Not connected yet")
        nowMs - parse(lastSeen) < DAY_MS -> Health(Tone.OK, "Active")
        else -> Health(Tone.WARN, "Not seen recently")
    }

    /** What to tell the parent about a device's protections; null when not reported or the device is not in use. */
    fun protectionNote(ownerStatus: String, protected: Boolean?, released: Boolean): Note? {
        if (released) return null
        if (protected == null || (ownerStatus != "active" && ownerStatus != "lost")) return null
        if (protected) return Note(true, "Protected: the app cannot be uninstalled.")
        return Note(
            false,
            "Not protected: this phone was not set up with a factory reset and the QR code, so the app can be uninstalled and the controls do not work. Set it up again from Add a device.",
        )
    }
}
