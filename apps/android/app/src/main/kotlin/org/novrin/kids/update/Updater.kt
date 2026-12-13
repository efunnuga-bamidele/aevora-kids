package org.novrin.kids.update

import org.novrin.kids.sync.HttpClient
import org.novrin.kids.sync.HttpRequest
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Streams [url] into [dest]. Throws [IOException] on a network failure or a non-2xx response. */
fun interface Downloader {
    @Throws(IOException::class)
    fun download(url: String, dest: File)
}

/**
 * Hands a verified APK to the system installer. Returns when the install session is committed; on failure abandons
 * the session and throws. The caller has lifted the install restriction ([InstallRestriction]).
 */
fun interface ApkInstaller {
    @Throws(IOException::class)
    fun install(apk: File)
}

/**
 * One self-update check: latest GitHub release, compare, download, verify SHA-256, install.
 * Only a Device Owner installs without the child seeing a prompt, so anything else does nothing.
 * Android itself refuses an APK signed with another key or with a lower versionCode.
 */
class Updater(
    private val http: HttpClient,
    private val downloader: Downloader,
    private val installer: ApkInstaller,
    private val installedVersionName: String,
    private val cacheDir: File,
    private val isDeviceOwner: () -> Boolean,
    private val isUnmetered: () -> Boolean,
    private val restriction: InstallRestriction,
) {
    enum class Outcome { NOT_DEVICE_OWNER, METERED, BUSY, OFFLINE, NO_RELEASE, UP_TO_DATE, SKIPPED, NO_CHECKSUM, CHECKSUM_MISMATCH, INSTALL_FAILED, INSTALL_COMMITTED }

    fun run(log: (String) -> Unit = {}): Outcome {
        if (!isDeviceOwner()) return Outcome.NOT_DEVICE_OWNER
        if (!tryLock()) return Outcome.BUSY
        try {
            if (restriction.recoverIfAbandoned()) log("put back the install restriction of an abandoned install")
            // The lock ends at commit, but the install and its status broadcast come later: one install at a time.
            if (restriction.installInProgress()) return Outcome.BUSY
            return check(log)
        } finally {
            unlock()
        }
    }

    private fun check(log: (String) -> Unit): Outcome {
        // A run killed mid-download leaves its file behind.
        val apk = File(cacheDir, APK_FILE)
        apk.delete()
        // Never on mobile data: WorkManager's UNMETERED constraint can be met when the job starts and lost later.
        if (!isUnmetered()) return Outcome.METERED
        val response = try {
            http.send(HttpRequest("GET", LATEST_URL, HEADERS))
        } catch (e: IOException) {
            log("release check failed: $e")
            return Outcome.OFFLINE
        }
        if (response.code != 200) {
            log("release check: HTTP ${response.code}")
            return Outcome.NO_RELEASE
        }
        val release = parseRelease(response.body) ?: return Outcome.NO_RELEASE
        val update = when (val d = decide(installedVersionName, release)) {
            Decision.UpToDate -> return Outcome.UP_TO_DATE
            is Decision.Skip -> { log(d.reason); return Outcome.SKIPPED }
            is Decision.Update -> d
        }
        val sums = try {
            http.send(HttpRequest("GET", update.sumsUrl, mapOf("User-Agent" to USER_AGENT)))
        } catch (e: IOException) {
            log("checksum download failed: $e")
            return Outcome.OFFLINE
        }
        val expected = sums.takeIf { it.code == 200 }?.let { sha256For(it.body, update.apkName) } ?: return Outcome.NO_CHECKSUM

        if (!isUnmetered()) return Outcome.METERED
        cacheDir.mkdirs()
        try {
            try {
                downloader.download(update.apkUrl, apk)
            } catch (e: IOException) {
                log("download failed: $e")
                return Outcome.OFFLINE
            }
            val actual = sha256Hex(apk)
            if (actual != expected) {
                log("checksum mismatch for ${update.apkName}: got $actual, expected $expected")
                return Outcome.CHECKSUM_MISMATCH
            }
            restriction.lift()
            try {
                installer.install(apk)
            } catch (e: IOException) {
                restriction.restore()
                log("install failed: $e")
                return Outcome.INSTALL_FAILED
            }
            log("installing ${update.tag} over $installedVersionName")
            return Outcome.INSTALL_COMMITTED
        } finally {
            // The committed session holds its own copy.
            apk.delete()
        }
    }

    companion object {
        const val LATEST_URL = "https://api.github.com/repos/efunnuga-bamidele/novrin-kids/releases/latest"
        const val USER_AGENT = "NovrinKids"
        const val APK_FILE = "update.apk"
        private val HEADERS = mapOf("User-Agent" to USER_AGENT, "Accept" to "application/vnd.github+json")

        /** One update at a time per process: the daily job and the after-boot job can start together. Guards the two below. */
        private val lock = Any()
        private var running = false

        /** A block that found the lock held ([nowOrAfterUpdate]): handed the lock as soon as it is let go. */
        private var deferred: (() -> Unit)? = null

        private fun tryLock(): Boolean = synchronized(lock) {
            if (running) false else { running = true; true }
        }

        /** Lets go of the lock, handing it first to a deferred block, which runs here. */
        private fun unlock() {
            while (true) {
                val next = synchronized(lock) { deferred.also { deferred = null; if (it == null) running = false } } ?: return
                try { next() } catch (e: RuntimeException) { /* the block reports its own failures */ }
            }
        }

        /**
         * [InstallRestriction.recoverIfAbandoned] for other workers (sync). Skipped while an update runs in this
         * process: between its lift and its session's creation no session is active yet.
         */
        fun recoverAbandonedInstall(restriction: InstallRestriction): Boolean = unlessUpdating { restriction.recoverIfAbandoned() }

        /**
         * Runs [block] holding the update lock, so no update starts meanwhile; returns false without running it while an
         * update runs in this process. For other workers that touch the install restriction.
         */
        fun unlessUpdating(block: () -> Boolean): Boolean {
            if (!tryLock()) return false
            try {
                return block()
            } finally {
                unlock()
            }
        }

        /**
         * Runs [block] holding the update lock: now if it is free, else once right after the holder lets go (on its
         * thread). Only the latest deferred block is kept. Returns true when it ran now.
         */
        fun nowOrAfterUpdate(block: () -> Unit): Boolean {
            synchronized(lock) {
                if (running) {
                    deferred = block
                    return false
                }
                running = true
            }
            try {
                block()
            } finally {
                unlock()
            }
            return true
        }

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
    }
}
