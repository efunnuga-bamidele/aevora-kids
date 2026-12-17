package org.novrin.kids.admin

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.util.Log
import androidx.core.content.IntentCompat
import org.novrin.kids.policy.AndroidDevicePolicyGateway
import org.novrin.kids.policy.PolicyManager
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import org.novrin.kids.sync.SyncWorker

/** Runs after QR provisioning makes the app Device Owner. Safe to run more than once. */
object Provisioning {
    /**
     * [adminExtras] must come only from an intent the system delivered to a component guarded by
     * BIND_DEVICE_ADMIN (the admin receiver, or the provisioning activities that declare it), never
     * from an intent any app can send.
     */
    fun onProvisioned(context: Context, adminExtras: PersistableBundle?) {
        val settings = Settings(KeystoreStore(context))
        if (adminExtras != null) {
            val kept = Enrolment.import({ key -> adminExtras.getString(key) }, settings)
            Log.i(TAG, "setup code kept for enrolment: $kept")
        }
        SyncWorker.syncNow(context)
        val policy = PolicyManager(AndroidDevicePolicyGateway(context), settings)
        policy.applyProtections()
        policy.grantSmsPermission()
        policy.grantNotificationPermission()
    }

    fun adminExtras(intent: Intent): PersistableBundle? =
        IntentCompat.getParcelableExtra(intent, DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, PersistableBundle::class.java)

    private const val TAG = "NovrinProvisioning"
}
