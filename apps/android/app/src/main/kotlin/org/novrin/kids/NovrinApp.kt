package org.novrin.kids

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import org.novrin.kids.data.DataFirewall
import org.novrin.kids.policy.PackageChange
import org.novrin.kids.policy.PhoneSchedule
import org.novrin.kids.policy.SetupModeWorker
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import kotlin.concurrent.thread

/**
 * Registers the package receiver: manifest receivers no longer get PACKAGE_ADDED on API 26+. A newly installed or
 * updated app gets the controls re-applied at once, so a banned package is hidden before the child opens it, and the
 * data firewall evaluated ([PackageChange]). Works while the process lives; every sync's re-apply is the backstop.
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
        // The fun-time tick follows the screen (SCREEN_ON/OFF reach run-time receivers only).
        // Never fatal: a throw here would crash every start of the process (SMS, sync, the data firewall).
        try {
            PhoneSchedule.start(this)
        } catch (e: RuntimeException) {
            Log.w("NovrinSchedule", "schedule timers not started", e)
        }
    }

    private class PackageReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pending = goAsync()
            // Off the main thread: setting Private DNS can take seconds.
            thread(name = "novrin-package-reapply") {
                val app = context.applicationContext
                try {
                    // A new app (not an update) ends a parent's install approval: one approval, one app.
                    val pkg = intent.data?.schemeSpecificPart
                    if (intent.action == Intent.ACTION_PACKAGE_ADDED && !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false) && pkg != null) {
                        Settings(KeystoreStore(app)).endInstallApprovalAfterInstall(pkg, System.currentTimeMillis())
                    }
                } catch (e: RuntimeException) {
                    Log.w("NovrinPolicy", "install approval not ended", e)
                }
                try {
                    PackageChange.handle(
                        evaluateFirewall = { DataFirewall.evaluateAsync(app) },
                        reapply = { SetupModeWorker.reapplyHoldingUpdateLock(app) },
                        onError = { step, e -> Log.w("NovrinPolicy", "$step after ${intent.action} failed", e) },
                    )
                } finally {
                    pending.finish()
                }
            }
        }
    }
}
