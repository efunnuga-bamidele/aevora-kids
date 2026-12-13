package org.aevora.kids.update

import org.aevora.kids.policy.Protection
import org.aevora.kids.testing.FakeGateway
import org.aevora.kids.testing.FakeHttp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class UpdaterTest {
    @TempDir
    lateinit var dir: File

    private val tag = "v0.1.2"
    private val apkName = "AevoraKids-Android-$tag.apk"
    private val apkUrl = "https://github.com/efunnuga-bamidele/aevora-kids/releases/download/$tag/$apkName"
    private val sumsUrl = "https://github.com/efunnuga-bamidele/aevora-kids/releases/download/$tag/SHA256SUMS-android.txt"
    private val apkBytes = "signed apk bytes".toByteArray()
    private val apkHash = MessageDigest.getInstance("SHA-256").digest(apkBytes).joinToString("") { "%02x".format(it) }

    private val http = FakeHttp()
    private val downloads = mutableListOf<String>()
    private var served = apkBytes
    private val installed = mutableListOf<ByteArray>()
    private var deviceOwner = true
    private var unmetered = true
    private var installerAction: () -> Unit = {}
    private val log = mutableListOf<String>()

    private fun updater(version: String = "0.1.1") = Updater(
        http = http,
        downloader = { url, dest -> downloads += url; dest.writeBytes(served) },
        installer = { apk -> installerAction(); installed += apk.readBytes() },
        installedVersionName = version,
        cacheDir = File(dir, "cache"),
        isDeviceOwner = { deviceOwner },
        isUnmetered = { unmetered },
    )

    private fun latest(tagName: String = tag, assets: List<Pair<String, String>> = listOf(apkName to apkUrl, "SHA256SUMS-android.txt" to sumsUrl)) {
        val list = assets.joinToString(",") { (n, u) -> """{"name":"$n","browser_download_url":"$u"}""" }
        http.on("GET", Updater.LATEST_URL, 200, """{"tag_name":"$tagName","assets":[$list]}""")
    }

    private fun sums(body: String) = http.on("GET", sumsUrl, 200, body)

    private fun cacheEmpty() = File(dir, "cache").listFiles().orEmpty().isEmpty()

    @BeforeEach
    fun setUp() {
        latest()
        sums("$apkHash  $apkName\n${"0".repeat(64)}  provisioning-$tag.json\n")
    }

    @Test
    fun `installs a newer release whose checksum matches, then deletes the download`() {
        assertEquals(Updater.Outcome.INSTALL_COMMITTED, updater().run { log += it })
        assertEquals(listOf(apkUrl), downloads)
        assertEquals(1, installed.size)
        assertTrue(installed[0].contentEquals(apkBytes))
        assertTrue(cacheEmpty())
        val latestRequest = http.requests.first()
        assertEquals("AevoraKids", latestRequest.headers["User-Agent"])
    }

    @Test
    fun `a checksum mismatch never installs and deletes the download`() {
        served = "tampered apk bytes".toByteArray()
        assertEquals(Updater.Outcome.CHECKSUM_MISMATCH, updater().run { log += it })
        assertEquals(listOf(apkUrl), downloads)
        assertTrue(installed.isEmpty())
        assertTrue(cacheEmpty())
    }

    @Test
    fun `no line for the APK in SHA256SUMS means no download`() {
        sums("$apkHash  AevoraParent-Android-$tag.apk\n")
        assertEquals(Updater.Outcome.NO_CHECKSUM, updater().run())
        assertTrue(downloads.isEmpty())
        assertTrue(installed.isEmpty())
    }

    @Test
    fun `equal, older and malformed releases download nothing`() {
        assertEquals(Updater.Outcome.UP_TO_DATE, updater("0.1.2").run())
        assertEquals(Updater.Outcome.UP_TO_DATE, updater("0.2.0").run())
        latest(tagName = "vfoo")
        assertEquals(Updater.Outcome.SKIPPED, updater().run())
        assertTrue(downloads.isEmpty())
        assertTrue(installed.isEmpty())
    }

    @Test
    fun `a release missing the APK asset is skipped`() {
        latest(assets = listOf("SHA256SUMS-android.txt" to sumsUrl))
        assertEquals(Updater.Outcome.SKIPPED, updater().run())
        assertTrue(downloads.isEmpty())
        assertTrue(installed.isEmpty())
    }

    @Test
    fun `not Device Owner does nothing at all`() {
        deviceOwner = false
        assertEquals(Updater.Outcome.NOT_DEVICE_OWNER, updater().run())
        assertTrue(http.requests.isEmpty())
        assertTrue(downloads.isEmpty())
    }

    @Test
    fun `never downloads on a metered network`() {
        unmetered = false
        assertEquals(Updater.Outcome.METERED, updater().run())
        assertTrue(http.requests.isEmpty())
        assertTrue(downloads.isEmpty())
    }

    @Test
    fun `network failures and missing releases install nothing`() {
        http.offline = true
        assertEquals(Updater.Outcome.OFFLINE, updater().run())
        http.offline = false
        http.on("GET", Updater.LATEST_URL, 404, """{"message":"Not Found"}""")
        assertEquals(Updater.Outcome.NO_RELEASE, updater().run())
        assertTrue(installed.isEmpty())
    }

    @Test
    fun `a failed install is reported and the download deleted`() {
        installerAction = { throw IOException("session refused") }
        assertEquals(Updater.Outcome.INSTALL_FAILED, updater().run())
        assertTrue(cacheEmpty())
    }

    @Test
    fun `a second update cannot start while one runs`() {
        var nested: Updater.Outcome? = null
        installerAction = { nested = updater().run() }
        assertEquals(Updater.Outcome.INSTALL_COMMITTED, updater().run())
        assertEquals(Updater.Outcome.BUSY, nested)
        // And the lock is released afterwards.
        installerAction = {}
        assertEquals(Updater.Outcome.INSTALL_COMMITTED, updater().run())
    }

    @Test
    fun `the install restriction is lifted for the install and put back after`() {
        val gateway = FakeGateway(isDeviceOwner = true)
        gateway.restrictions += Protection.INSTALL_APPS.restriction
        val r = InstallRestriction(gateway)
        assertTrue(r.lift())
        assertFalse(Protection.INSTALL_APPS.restriction in gateway.restrictions)
        r.restore(true)
        assertTrue(Protection.INSTALL_APPS.restriction in gateway.restrictions)

        // A parent who relaxed it keeps it relaxed.
        gateway.restrictions.clear()
        assertFalse(r.lift())
        r.restore(false)
        assertTrue(gateway.restrictions.isEmpty())
    }
}
