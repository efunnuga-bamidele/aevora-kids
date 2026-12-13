package org.novrin.parent.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.File
import java.security.MessageDigest

/**
 * The parts of the in-app update that need no Android: reading GitHub's latest-release JSON, comparing versions,
 * and checking the downloaded APK against SHA256SUMS-android.txt. [Updater] does the network, dialog and install.
 */

/** Name of the checksum file the release workflow attaches to every Android release. */
const val SUMS_ASSET = "SHA256SUMS-android.txt"

/** The Novrin Parent APK attached to release [tag] (scripts/android-parent-release-asset.sh). */
fun apkAssetName(tag: String) = "NovrinParent-Android-$tag.apk"

/** MAJOR.MINOR.PATCH, compared numerically, so 0.10.0 is newer than 0.9.9. */
data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {
    override fun compareTo(other: Version) = compareValuesBy(this, other, Version::major, Version::minor, Version::patch)

    companion object {
        private val PATTERN = Regex("""v?(\d{1,9})\.(\d{1,9})\.(\d{1,9})""")

        /** "v1.2.3" or "1.2.3"; null for anything else (pre-release suffixes, missing parts, text). */
        fun parse(text: String): Version? {
            val m = PATTERN.matchEntire(text.trim()) ?: return null
            val (a, b, c) = m.destructured
            return Version(a.toInt(), b.toInt(), c.toInt())
        }
    }
}

/** True only if both parse and [tag] is a higher version than [current]. */
fun isNewer(tag: String, current: String): Boolean {
    val t = Version.parse(tag) ?: return false
    val c = Version.parse(current) ?: return false
    return t > c
}

/** A release that can update this app: its tag and the download URLs of the APK and the checksum file. */
data class AvailableUpdate(val tag: String, val apkName: String, val apkUrl: String, val sumsUrl: String)

private val json = Json { ignoreUnknownKeys = true }

/**
 * Reads a GitHub `releases/latest` response. Returns the update if the release is newer than [currentVersion],
 * is neither a draft nor a pre-release, and carries both NovrinParent-Android-<tag>.apk and SHA256SUMS-android.txt;
 * null otherwise, including for JSON that is not a release.
 */
fun findUpdate(releaseJson: String, currentVersion: String): AvailableUpdate? {
    val release = runCatching { json.parseToJsonElement(releaseJson) as? JsonObject }.getOrNull() ?: return null
    val tag = release.string("tag_name") ?: return null
    if (release.flag("draft") || release.flag("prerelease")) return null
    if (!isNewer(tag, currentVersion)) return null

    val assets = (release["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    fun urlOf(name: String) = assets.firstOrNull { it.string("name") == name }?.string("browser_download_url")
        ?.takeIf { it.startsWith("https://") }

    val apkName = apkAssetName(tag)
    val apkUrl = urlOf(apkName) ?: return null
    val sumsUrl = urlOf(SUMS_ASSET) ?: return null
    return AvailableUpdate(tag, apkName, apkUrl, sumsUrl)
}

private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true

private val SUMS_LINE = Regex("""([0-9A-Fa-f]{64}) [ *](.+)""")

/**
 * The lowercase SHA-256 that a `sha256sum` listing gives for [fileName]; null if the file is not listed or is listed
 * with two different checksums.
 */
fun checksumFor(sums: String, fileName: String): String? {
    val found = sums.lineSequence()
        .mapNotNull { SUMS_LINE.matchEntire(it.trimEnd('\r')) }
        .filter { it.groupValues[2] == fileName }
        .map { it.groupValues[1].lowercase() }
        .toSet()
    return found.singleOrNull()
}

/** Lowercase hex SHA-256 of [file]. */
fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** True only if [sums] lists [fileName] with exactly the SHA-256 of [file]. */
fun verifyChecksum(file: File, fileName: String, sums: String): Boolean {
    val expected = checksumFor(sums, fileName) ?: return false
    return sha256Hex(file) == expected
}
