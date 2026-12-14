package org.novrin.parent.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** A query's answer and when it was fetched. */
data class Fetched(val body: String, val fetchedAtMs: Long, val fromCache: Boolean)

@Serializable
private data class Entry(val fetchedAtMs: Long, val body: String)

/** The last JSON answer per query, on disk in app-private storage, so screens show it when the phone is offline. */
class JsonCache(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true }

    fun put(key: String, body: String, fetchedAtMs: Long) {
        dir.mkdirs()
        val tmp = File(dir, "$key.tmp")
        tmp.writeText(json.encodeToString(Entry.serializer(), Entry(fetchedAtMs, body)))
        val file = File(dir, "$key.json")
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    fun get(key: String): Fetched? {
        val file = File(dir, "$key.json")
        if (!file.exists()) return null
        return runCatching { json.decodeFromString(Entry.serializer(), file.readText()) }.getOrNull()
            ?.let { Fetched(it.body, it.fetchedAtMs, fromCache = true) }
    }

    /** Signing out forgets the family's data on this phone. */
    fun clear() {
        dir.deleteRecursively()
    }
}

/**
 * Fetches [key] with [fetch] and caches the answer; when the network fails, returns the cached answer instead.
 * Throws the network error only when there is nothing cached. A refused session is never hidden by the cache.
 */
fun JsonCache.fetchOrCached(key: String, nowMs: Long, fetch: () -> String): Fetched = try {
    val body = fetch()
    put(key, body, nowMs)
    Fetched(body, nowMs, fromCache = false)
} catch (e: IOException) {
    if (e is SignedOutException) throw e
    get(key) ?: throw e
}
