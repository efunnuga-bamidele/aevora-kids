package org.aevora.kids.policy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import org.aevora.kids.store.KeystoreStore
import org.aevora.kids.store.Settings
import org.aevora.kids.store.StoreUnreadableException
import org.aevora.kids.sync.SyncWorker

/** Re-applies the protections after a reboot or an app update, so they never wait for someone to open the app. */
class ReapplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = Settings(KeystoreStore(context))
        val policy = PolicyManager(AndroidDevicePolicyGateway(context), settings)
        // Both calls are no-ops unless Device Owner.
        val applied = policy.applyProtections()
        if (applied) policy.grantSmsPermission()
        Log.i(TAG, "${intent.action}: protections re-applied: $applied")
        // The first sync after boot fetches the rules even on mobile data (SyncEngine.rulesDue).
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            try { settings.rulesFetchedAt = 0L } catch (e: StoreUnreadableException) { /* nothing to sync */ }
        }
        SyncWorker.syncNow(context)
    }

    private companion object {
        const val TAG = "AevoraPolicy"
    }
}
