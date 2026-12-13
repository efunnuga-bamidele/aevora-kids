package org.novrin.kids

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import org.novrin.kids.policy.SetupModeWorker
import kotlin.concurrent.thread

/**
 * Registers the package receiver: manifest receivers no longer get PACKAGE_ADDED on API 26+. A newly installed or
 * updated app gets the controls re-applied at once, so a banned package is hidden before the child opens it. Works while
 * the process lives; every sync's re-apply is the backstop.
 */
class NovrinApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        // System broadcasts still reach a not-exported receiver.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) registerReceiver(PackageReceiver(), filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(PackageReceiver(), filter)
    }

    private class PackageReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pending = goAsync()
            // Off the main thread: setting Private DNS can take seconds.
            thread(name = "novrin-package-reapply") {
                try {
                    SetupModeWorker.reapply(context.applicationContext)
                } catch (e: RuntimeException) {
                    Log.w("NovrinPolicy", "re-apply after ${intent.action} failed", e)
                } finally {
                    pending.finish()
                }
            }
        }
    }
}
