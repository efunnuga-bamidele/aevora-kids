package org.aevora.kids.admin

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import android.util.Log
import androidx.core.content.IntentCompat
import org.aevora.kids.policy.AndroidDevicePolicyGateway
import org.aevora.kids.policy.PolicyManager
import org.aevora.kids.store.KeystoreStore
import org.aevora.kids.store.Settings

/** Runs after QR provisioning makes the app Device Owner. Safe to run more than once. */
object Provisioning {
    fun onProvisioned(context: Context, intent: Intent?) {
        val settings = Settings(KeystoreStore(context))
        val extras = intent?.let {
            IntentCompat.getParcelableExtra(it, DevicePolicyManager.EXTRA_PROVISIONING_ADMIN_EXTRAS_BUNDLE, PersistableBundle::class.java)
        }
        if (extras != null) {
            val imported = Enrolment.import({ key -> extras.getString(key) }, settings)
            Log.i(TAG, "enrolment values imported: $imported")
        }
        val policy = PolicyManager(AndroidDevicePolicyGateway(context), settings)
        policy.applyProtections()
        policy.grantSmsPermission()
    }

    private const val TAG = "AevoraProvisioning"
}
