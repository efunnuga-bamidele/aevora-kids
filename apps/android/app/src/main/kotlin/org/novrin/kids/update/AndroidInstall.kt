package org.novrin.kids.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import org.novrin.kids.policy.AndroidDevicePolicyGateway
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import org.novrin.kids.store.StoreUnreadableException
import org.novrin.kids.sync.Clock
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection

private const val TAG = "NovrinUpdate"

/**
 * [Downloader] on [HttpURLConnection]; follows GitHub's redirect to its download host (both HTTPS). [open] makes the
 * connection, e.g. Network::openConnection to keep the download (redirect included) on one network.
 */
class UrlConnectionDownloader(
    private val timeoutMillis: Int = 30_000,
    private val open: (URL) -> URLConnection = { it.openConnection() },
) : Downloader {
    override fun download(url: String, dest: File) {
        val conn = open(URL(url)) as HttpURLConnection
        try {
            conn.connectTimeout = timeoutMillis
            conn.readTimeout = timeoutMillis
            conn.useCaches = false
            conn.setRequestProperty("User-Agent", Updater.USER_AGENT)
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code for $url")
            conn.inputStream.use { input -> dest.outputStream().use { input.copyTo(it) } }
        } finally {
            conn.disconnect()
        }
    }
}

/** The device's [InstallRestriction]: the real policy gateway, clock and install sessions. */
fun deviceInstallRestriction(context: Context, settings: Settings): InstallRestriction {
    val app = context.applicationContext
    return InstallRestriction(AndroidDevicePolicyGateway(app), settings, Clock(System::currentTimeMillis)) {
        // Being written (an open session) or committed and not finished; a finished session is removed from the list.
        // An uncommitted session left by a killed process is neither, and is no reason to wait.
        app.packageManager.packageInstaller.mySessions.any { it.isActive || it.isCommitted }
    }
}

/**
 * [ApkInstaller] on a PackageInstaller session. As Device Owner the system installs without asking anyone
 * (API 31+ also needs USER_ACTION_NOT_REQUIRED). [InstallResultReceiver] logs the outcome and puts the install
 * restriction back.
 */
class PackageInstallerApkInstaller(context: Context) : ApkInstaller {
    private val app = context.applicationContext

    override fun install(apk: File) {
        val installer = app.packageManager.packageInstaller
        var sessionId = -1
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(app.packageName)
                setSize(apk.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }
            sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                session.commit(InstallResultReceiver.statusSender(app, sessionId))
            }
        } catch (e: Exception) {
            if (sessionId != -1) runCatching { installer.abandonSession(sessionId) }
            throw e as? IOException ?: IOException("install session failed", e)
        }
    }
}

/** Receives the install session's status: logs it and puts back the install restriction lifted for it. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> Log.i(TAG, "update installed")
            // Only a Device Owner installs, so this should not happen. The child is never shown the prompt: the
            // session is dropped and the next daily check tries again.
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                Log.w(TAG, "update needs user action; abandoned: $message")
                val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                if (sessionId != -1) runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
            }
            else -> Log.w(TAG, "update install failed: status $status: $message")
        }
        // Settings decide what is put back, so a parent's change made during the install is kept.
        try {
            deviceInstallRestriction(context, Settings(KeystoreStore(context))).restore()
        } catch (e: StoreUnreadableException) {
            Log.w(TAG, "install restriction: settings unreadable", e)
        }
    }

    companion object {
        private const val ACTION = "org.novrin.kids.update.INSTALL_STATUS"

        fun statusSender(context: Context, sessionId: Int): IntentSender {
            val intent = Intent(context, InstallResultReceiver::class.java).setAction(ACTION)
            // Mutable: the installer adds the status extras. The intent is explicit, so no other app receives it.
            // One PendingIntent per session (request code), so a later session never overwrites an earlier one's.
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            return PendingIntent.getBroadcast(context, sessionId, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable).intentSender
        }
    }
}
