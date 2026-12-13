package org.aevora.kids.update

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Pure decision logic for the self-update (docs/ANDROID_PROVISIONING.md, "Automatic updates"). No Android types,
 * so all of it runs in JVM unit tests.
 */

/** MAJOR.MINOR.PATCH, compared numerically. */
data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {
    override fun compareTo(other: Version): Int = compareValuesBy(this, other, Version::major, Version::minor, Version::patch)

    override fun toString() = "$major.$minor.$patch"

    companion object {
        private val NAME = Regex("""^(\d{1,9})\.(\d{1,9})\.(\d{1,9})$""")

        // A release tag: v, MAJOR.MINOR.PATCH, then an optional -suffix that does not change the number
        // (the release workflow derives versionName/versionCode the same way: scripts/android-version.sh).
        private val TAG = Regex("""^v(\d{1,9})\.(\d{1,9})\.(\d{1,9})(-[0-9A-Za-z._+-]+)?$""")

        /** BuildConfig.VERSION_NAME, e.g. "0.1.1". Null when it is not MAJOR.MINOR.PATCH. */
        fun parseName(name: String): Version? = NAME.matchEntire(name)?.let(::of)

        /** A release tag, e.g. "v0.1.2" or "v0.1.2-rc1". Null when malformed. */
        fun parseTag(tag: String): Version? = TAG.matchEntire(tag)?.let(::of)

        private fun of(m: MatchResult) = Version(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
    }
}

/** The fields of GitHub's "latest release" response that the updater uses: asset name to download URL. */
data class Release(val tag: String, val assets: Map<String, String>)

const val SUMS_ASSET = "SHA256SUMS-android.txt"

fun apkAssetName(tag: String) = "AevoraKids-Android-$tag.apk"

/** Parses GET /repos/{owner}/{repo}/releases/latest. Null when the body is not a release. */
fun parseRelease(json: String): Release? {
    val o = try {
        Json.parseToJsonElement(json) as? JsonObject
    } catch (e: SerializationException) {
        null
    } ?: return null
    val tag = (o["tag_name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    val assets = (o["assets"] as? JsonArray).orEmpty().mapNotNull { a ->
        val asset = a as? JsonObject ?: return@mapNotNull null
        val name = (asset["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
        val url = (asset["browser_download_url"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
        name to url
    }.toMap()
    return Release(tag, assets)
}

/**
 * The SHA-256 (lowercase hex) that a `sha256sum` output lists for [fileName], or null when it is missing, malformed
 * or listed twice with different values. Accepts text ("hash  name") and binary ("hash *name") lines.
 */
fun sha256For(sums: String, fileName: String): String? {
    val line = Regex("""^([0-9a-fA-F]{64}) [ *](.+)$""")
    val found = sums.lineSequence()
        .mapNotNull { line.matchEntire(it.trimEnd('\r')) }
        .filter { it.groupValues[2] == fileName }
        .map { it.groupValues[1].lowercase() }
        .toSet()
    return found.singleOrNull()
}

sealed interface Decision {
    /** The release is not newer than the installed version. */
    data object UpToDate : Decision

    /** Nothing to do, with the reason for the log: bad tag, bad installed version, missing asset. */
    data class Skip(val reason: String) : Decision

    data class Update(val tag: String, val apkName: String, val apkUrl: String, val sumsUrl: String) : Decision
}

/** Whether to install [release] over the installed [installedVersionName]. Only plain vMAJOR.MINOR.PATCH tags are targets. */
fun decide(installedVersionName: String, release: Release): Decision {
    val installed = Version.parseName(installedVersionName) ?: return Decision.Skip("installed version '$installedVersionName' is not MAJOR.MINOR.PATCH")
    val offered = Version.parseTag(release.tag) ?: return Decision.Skip("release tag '${release.tag}' is not vMAJOR.MINOR.PATCH")
    // v0.2.0-rc1 builds as versionName 0.2.0, so a phone that installed it would never take the final v0.2.0.
    // The release workflow marks such tags as prereleases; this holds if one is published as the latest anyway.
    if ('-' in release.tag) return Decision.Skip("release tag '${release.tag}' is a prerelease")
    if (offered <= installed) return Decision.UpToDate
    val apkName = apkAssetName(release.tag)
    val apkUrl = release.assets[apkName] ?: return Decision.Skip("release ${release.tag} has no $apkName")
    val sumsUrl = release.assets[SUMS_ASSET] ?: return Decision.Skip("release ${release.tag} has no $SUMS_ASSET")
    return Decision.Update(release.tag, apkName, apkUrl, sumsUrl)
}
