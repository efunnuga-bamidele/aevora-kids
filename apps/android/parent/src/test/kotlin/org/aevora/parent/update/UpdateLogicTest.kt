package org.aevora.parent.update

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class UpdateLogicTest {
    @Test
    fun `a higher tag is newer, compared number by number`() {
        assertTrue(isNewer("v0.1.2", "0.1.1"))
        assertTrue(isNewer("v0.2.0", "0.1.9"))
        assertTrue(isNewer("v1.0.0", "0.9.9"))
        assertTrue(isNewer("v0.10.0", "0.9.0"))
    }

    @Test
    fun `an older or equal tag is not newer`() {
        assertFalse(isNewer("v0.1.0", "0.1.1"))
        assertFalse(isNewer("v0.9.0", "0.10.0"))
        assertFalse(isNewer("v0.1.1", "0.1.1"))
        assertFalse(isNewer("0.1.1", "v0.1.1"))
    }

    @Test
    fun `malformed tags or versions are never newer`() {
        for (tag in listOf("", "v", "v1", "v1.2", "v1.2.3.4", "v1.2.3-beta", "latest", "v1.x.3", "vv1.2.3",
            "v99999999999.0.0", "1.2.3 extra")) {
            assertFalse(isNewer(tag, "0.1.1"), tag)
        }
        assertFalse(isNewer("v9.9.9", "dev"))
        assertNull(Version.parse("v1.2.3-rc1"))
        assertEquals(Version(1, 2, 3), Version.parse("v1.2.3"))
    }

    @Test
    fun `picks the Aevora Parent APK for the tag and the checksum file`() {
        val update = findUpdate(release("v0.2.0"), "0.1.1")
        assertEquals(
            AvailableUpdate(
                tag = "v0.2.0",
                apkName = "AevoraParent-Android-v0.2.0.apk",
                apkUrl = "https://github.com/o/r/releases/download/v0.2.0/AevoraParent-Android-v0.2.0.apk",
                sumsUrl = "https://github.com/o/r/releases/download/v0.2.0/SHA256SUMS-android.txt",
            ),
            update,
        )
    }

    @Test
    fun `no update when the release is not newer`() {
        assertNull(findUpdate(release("v0.1.1"), "0.1.1"))
        assertNull(findUpdate(release("v0.1.0"), "0.1.1"))
    }

    @Test
    fun `no update without the APK for this exact tag or without the checksum file`() {
        assertNull(findUpdate(release("v0.2.0", apkTag = "v0.1.9"), "0.1.1"))
        assertNull(findUpdate(release("v0.2.0", names = listOf("AevoraKids-Android-v0.2.0.apk", SUMS_ASSET)), "0.1.1"))
        assertNull(findUpdate(release("v0.2.0", names = listOf("AevoraParent-Android-v0.2.0.apk")), "0.1.1"))
    }

    @Test
    fun `drafts, pre-releases, non-https assets and junk JSON give no update`() {
        assertNull(findUpdate(release("v0.2.0", extra = """"draft": true,"""), "0.1.1"))
        assertNull(findUpdate(release("v0.2.0", extra = """"prerelease": true,"""), "0.1.1"))
        assertNull(findUpdate(release("v0.2.0", base = "http://github.com/o/r/releases/download"), "0.1.1"))
        assertNull(findUpdate("""{"message": "Not Found"}""", "0.1.1"))
        assertNull(findUpdate("[]", "0.1.1"))
        assertNull(findUpdate("not json", "0.1.1"))
    }

    @Test
    fun `finds the checksum line for a file in a sha256sum listing`() {
        val sums = """
            ${"a".repeat(64)}  AevoraKids-Android-v0.2.0.apk
            ${"B".repeat(64)}  AevoraParent-Android-v0.2.0.apk
            ${"c".repeat(64)} *provisioning-v0.2.0.json
        """.trimIndent().replace("\n", "\r\n")
        assertEquals("b".repeat(64), checksumFor(sums, "AevoraParent-Android-v0.2.0.apk"))
        assertEquals("c".repeat(64), checksumFor(sums, "provisioning-v0.2.0.json"))
        assertNull(checksumFor(sums, "AevoraParent-Android-v0.1.0.apk"))
        assertNull(checksumFor(sums, "Android-v0.2.0.apk"))
    }

    @Test
    fun `a file listed with two different checksums has none`() {
        val sums = "${"a".repeat(64)}  x.apk\n${"b".repeat(64)}  x.apk\n"
        assertNull(checksumFor(sums, "x.apk"))
    }

    @Test
    fun `the downloaded APK passes only with its own checksum`(@TempDir dir: File) {
        val apk = File(dir, "AevoraParent-Android-v0.2.0.apk").apply { writeText("abc") }
        // sha256("abc")
        val good = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(good, sha256Hex(apk))
        assertTrue(verifyChecksum(apk, apk.name, "$good  ${apk.name}\n"))
    }

    @Test
    fun `a checksum mismatch is rejected`(@TempDir dir: File) {
        val apk = File(dir, "AevoraParent-Android-v0.2.0.apk").apply { writeText("abc, tampered") }
        val listed = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertFalse(verifyChecksum(apk, apk.name, "$listed  ${apk.name}\n"))
        assertFalse(verifyChecksum(apk, apk.name, "$listed  some-other.apk\n"))
    }

    private fun release(
        tag: String,
        apkTag: String = tag,
        names: List<String> = listOf("AevoraKids-Android-$tag.apk", apkAssetName(apkTag), SUMS_ASSET),
        base: String = "https://github.com/o/r/releases/download",
        extra: String = "",
    ): String {
        val assets = names.joinToString(",") {
            """{"name": "$it", "size": 10, "browser_download_url": "$base/$tag/$it"}"""
        }
        return """{"tag_name": "$tag", "name": "Aevora $tag", $extra "assets": [$assets], "body": "notes"}"""
    }
}
