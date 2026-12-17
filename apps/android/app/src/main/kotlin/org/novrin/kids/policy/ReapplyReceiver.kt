package org.novrin.kids.policy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import org.novrin.kids.store.StoreUnreadableException
import org.novrin.kids.sync.SyncWorker
import kotlin.concurrent.thread

/** Re-applies the protections after a reboot or an app update, so they never wait for someone to open the app. */
class ReapplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        val app = context.applicationContext
        // Off the main thread (setting Private DNS can take seconds), the steps still one after another in this order.
        thread(name = "novrin-reapply") {
            try {
                reapply(app, intent.action)
            } catch (e: RuntimeException) {
                Log.w(TAG, "${intent.action}: re-apply failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private fun reapply(context: Context, action: String?) {
        val settings = Settings(KeystoreStore(context))
        val policy = PhoneSchedule.policy(context, settings)
        // Both calls are no-ops unless Device Owner.
        val applied = policy.applyProtections()
        if (applied) {
            policy.grantSmsPermission()
            policy.grantNotificationPermission()
        }
        Log.i(TAG, "$action: protections re-applied: $applied")
        // The first sync after boot fetches the rules even on mobile data (SyncEngine.rulesDue).
        if (action == Intent.ACTION_BOOT_COMPLETED) {
            try { settings.rulesFetchedAt = 0L } catch (e: StoreUnreadableException) { /* nothing to sync */ }
        }
        // Released: no job is started again (applyProtections above finished an interrupted release).
        val released = try { settings.released } catch (e: StoreUnreadableException) { false }
        if (!released) SyncWorker.syncNow(context)
    }

    private companion object {
        const val TAG = "NovrinPolicy"
    }
}
