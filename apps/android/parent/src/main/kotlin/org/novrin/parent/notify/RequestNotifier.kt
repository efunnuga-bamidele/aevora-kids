package org.novrin.parent.notify

import org.novrin.parent.data.RequestItem
import org.novrin.parent.data.RequestsSource
import org.novrin.parent.data.SignedOutException
import org.novrin.parent.domain.Devices
import org.novrin.parent.domain.Requests
import java.io.File

/**
 * Whether a notification can be shown. Asking for POST_NOTIFICATIONS exists from Android 13 (API 33); below that it is
 * never granted at runtime yet notifications are allowed unless the parent turned them, or the channel, off.
 */
fun mayNotify(sdkInt: Int, permissionGranted: Boolean, appEnabled: Boolean, channelEnabled: Boolean): Boolean =
    appEnabled && channelEnabled && (sdkInt < 33 || permissionGranted)

/** The ids of requests already notified, kept between checks. */
interface NotifiedIds {
    fun load(): Set<String>
    fun save(ids: Set<String>)
}

/** One id per line in a file (in no-backup storage on the phone). An unreadable file counts as none notified. */
class FileNotifiedIds(private val file: File) : NotifiedIds {
    override fun load(): Set<String> = runCatching { file.readLines().filter { it.isNotBlank() }.toSet() }.getOrDefault(emptySet())
    override fun save(ids: Set<String>) {
        file.parentFile?.mkdirs()
        file.writeText(ids.joinToString("\n"))
    }
}

/**
 * The background check for new requests: reads what is waiting with the stored session (never signs in) and posts
 * one notification per request not notified before. Nothing happens when signed out.
 */
class RequestNotifier(
    private val signedIn: () -> Boolean,
    private val source: RequestsSource,
    private val notified: NotifiedIds,
    private val post: (id: String, title: String, text: String) -> Unit,
) {
    /** Returns how many notifications were posted. */
    fun run(): Int {
        if (!signedIn()) return 0
        val page = try {
            source.load()
        } catch (_: SignedOutException) {
            return 0
        }
        val seen = notified.load()
        val fresh = page.pending.filter { it.id !in seen }
        for (r in fresh) post(r.id, title(page.names[r.childId], r), Requests.describeDetail(r.kind, r.detail))
        // Only ids still waiting are kept, so the list does not grow forever.
        notified.save(page.pending.map { it.id }.toSet())
        return fresh.size
    }

    companion object {
        fun title(childName: String?, r: RequestItem) = "${childName ?: "Child"} asks: ${Devices.kindLabel(r.kind)}"
    }
}
