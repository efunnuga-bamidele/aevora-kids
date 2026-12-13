package org.aevora.kids.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import org.aevora.kids.policy.AndroidDevicePolicyGateway
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

private const val TAG = "AevoraUpdate"

/** [Downloader] on [HttpURLConnection]; follows GitHub's redirect to its download host (both HTTPS). */
class UrlConnectionDownloader(private val timeoutMillis: Int = 30_000) : Downloader {
    override fun download(url: String, dest: File) {
        val conn = URL(url).openConnection() as HttpURLConnection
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

/**
 * [ApkInstaller] on a PackageInstaller session. As Device Owner the system installs without asking anyone
 * (API 31+ also needs USER_ACTION_NOT_REQUIRED). [InstallResultReceiver] logs the outcome.
 */
class PackageInstallerApkInstaller(context: Context) : ApkInstaller {
    private val app = context.applicationContext

    override fun install(apk: File) {
        val restriction = InstallRestriction(AndroidDevicePolicyGateway(app))
        val lifted = restriction.lift()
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
                session.commit(InstallResultReceiver.statusSender(app, lifted))
            }
        } catch (e: Exception) {
            if (sessionId != -1) runCatching { installer.abandonSession(sessionId) }
            restriction.restore(lifted)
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
        InstallRestriction(AndroidDevicePolicyGateway(context)).restore(intent.getBooleanExtra(EXTRA_LIFTED, false))
    }

    companion object {
        private const val ACTION = "org.aevora.kids.update.INSTALL_STATUS"
        private const val EXTRA_LIFTED = "lifted"

        fun statusSender(context: Context, lifted: Boolean): IntentSender {
            val intent = Intent(context, InstallResultReceiver::class.java).setAction(ACTION).putExtra(EXTRA_LIFTED, lifted)
            // Mutable: the installer adds the status extras. The intent is explicit, so no other app receives it.
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or mutable).intentSender
        }
    }
}
