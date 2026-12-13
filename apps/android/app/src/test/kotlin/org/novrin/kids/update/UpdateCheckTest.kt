package org.novrin.kids.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UpdateCheckTest {
    private val hashA = "a".repeat(64)
    private val hashB = "B".repeat(64)

    private fun release(tag: String, vararg names: String) = Release(tag, names.associateWith { "https://dl/$it" })

    private fun full(tag: String) = release(tag, apkAssetName(tag), SUMS_ASSET, "NovrinParent-Android-$tag.apk")

    @Test
    fun `versions compare numerically, not as text`() {
        assertTrue(Version(0, 1, 10) > Version(0, 1, 9))
        assertTrue(Version(0, 10, 0) > Version(0, 9, 99))
        assertTrue(Version(1, 0, 0) > Version(0, 99, 99))
        assertEquals(0, Version(0, 1, 1).compareTo(Version(0, 1, 1)))
    }

    @Test
    fun `tags parse with an optional suffix, malformed tags do not`() {
        assertEquals(Version(0, 1, 2), Version.parseTag("v0.1.2"))
        assertEquals(Version(1, 2, 3), Version.parseTag("v1.2.3-rc1"))
        for (bad in listOf("vfoo", "0.1.2", "v1.2", "v1.2.3.4", "v1.2.x", "", "v1.2.3-", "V1.2.3", "v01234567890.0.0")) {
            assertNull(Version.parseTag(bad), bad)
        }
        assertEquals(Version(0, 1, 1), Version.parseName("0.1.1"))
        assertNull(Version.parseName("0.1.1-debug"))
    }

    @Test
    fun `a newer release with both assets is an update`() {
        val d = decide("0.1.1", full("v0.1.2"))
        assertEquals(Decision.Update("v0.1.2", "NovrinKids-Android-v0.1.2.apk", "https://dl/NovrinKids-Android-v0.1.2.apk", "https://dl/$SUMS_ASSET"), d)
        assertTrue(decide("0.9.9", full("v0.10.0")) is Decision.Update)
    }

    @Test
    fun `equal or older releases are up to date`() {
        assertEquals(Decision.UpToDate, decide("0.1.1", full("v0.1.1")))
        assertEquals(Decision.UpToDate, decide("0.2.0", full("v0.1.9")))
    }

    @Test
    fun `a suffixed tag is never an update target, even when it is the latest release`() {
        // v0.2.0-rc1 builds as 0.2.0: a phone that took it would never move on to the final v0.2.0.
        for (tag in listOf("v0.2.0-rc1", "v0.10.0-beta.2", "v1.0.0-smoke", "v0.1.2-rc1")) {
            assertEquals(Decision.Skip("release tag '$tag' is a prerelease"), decide("0.1.1", full(tag)), tag)
        }
        assertTrue(decide("0.1.1", full("v0.2.0")) is Decision.Update)
    }

    @Test
    fun `a malformed tag or installed version is skipped`() {
        assertTrue(decide("0.1.1", full("vfoo")) is Decision.Skip)
        assertTrue(decide("0.1.1", full("nightly")) is Decision.Skip)
        assertTrue(decide("dev", full("v9.0.0")) is Decision.Skip)
    }

    @Test
    fun `a release without the APK or the checksums is skipped`() {
        assertTrue(decide("0.1.1", release("v0.1.2", SUMS_ASSET)) is Decision.Skip)
        assertTrue(decide("0.1.1", release("v0.1.2", apkAssetName("v0.1.2"))) is Decision.Skip)
        // The APK of another tag does not count.
        assertTrue(decide("0.1.1", release("v0.1.2", apkAssetName("v0.1.1"), SUMS_ASSET)) is Decision.Skip)
    }

    @Test
    fun `parses the GitHub latest-release response`() {
        val json = """
            {"tag_name":"v0.1.2","draft":false,"assets":[
              {"name":"NovrinKids-Android-v0.1.2.apk","size":5,"browser_download_url":"https://github.com/x/releases/download/v0.1.2/NovrinKids-Android-v0.1.2.apk"},
              {"name":"SHA256SUMS-android.txt","browser_download_url":"https://github.com/x/releases/download/v0.1.2/SHA256SUMS-android.txt"},
              {"name":"broken"}
            ]}
        """.trimIndent()
        val r = parseRelease(json)!!
        assertEquals("v0.1.2", r.tag)
        assertEquals(setOf("NovrinKids-Android-v0.1.2.apk", SUMS_ASSET), r.assets.keys)
        assertNull(parseRelease("""{"message":"Not Found"}"""))
        assertNull(parseRelease("not json"))
        assertNull(parseRelease("[]"))
        assertEquals(Release("v1.0.0", emptyMap()), parseRelease("""{"tag_name":"v1.0.0"}"""))
    }

    @Test
    fun `finds the APK's line in SHA256SUMS`() {
        val sums = "$hashA  NovrinKids-Android-v0.1.2.apk\n$hashB *provisioning-v0.1.2.json\r\n${"c".repeat(64)}  NovrinParent-Android-v0.1.2.apk\n"
        assertEquals(hashA, sha256For(sums, "NovrinKids-Android-v0.1.2.apk"))
        assertEquals(hashB.lowercase(), sha256For(sums, "provisioning-v0.1.2.json"))
        assertNull(sha256For(sums, "NovrinKids-Android-v0.1.3.apk"))
        // Not a prefix or suffix match.
        assertNull(sha256For("$hashA  xNovrinKids-Android-v0.1.2.apk", "NovrinKids-Android-v0.1.2.apk"))
        assertNull(sha256For("${"a".repeat(63)}  NovrinKids-Android-v0.1.2.apk", "NovrinKids-Android-v0.1.2.apk"))
        assertNull(sha256For("$hashA  a.apk\n$hashB  a.apk", "a.apk"))
        assertEquals(hashA, sha256For("$hashA  a.apk\n$hashA  a.apk", "a.apk"))
        assertNull(sha256For("", "a.apk"))
    }
}
