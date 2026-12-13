package org.novrin.kids.admin

import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.os.Bundle
import org.novrin.kids.ui.MainActivity

/** GET_PROVISIONING_MODE: the setup wizard asks which mode we want. We only support a fully managed (Device Owner) phone. */
class ProvisioningModeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val result = Intent().putExtra(
            DevicePolicyManager.EXTRA_PROVISIONING_MODE,
            DevicePolicyManager.PROVISIONING_MODE_FULLY_MANAGED_DEVICE,
        )
        setResult(RESULT_OK, result)
        finish()
    }
}

/**
 * ADMIN_POLICY_COMPLIANCE (Android 12+): apply policies before the setup wizard finishes. The system
 * delivers the admin extras here; the manifest guards this activity with BIND_DEVICE_ADMIN, so only the
 * system can start it and its extras can be trusted.
 */
class PolicyComplianceActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Provisioning.onProvisioned(this, Provisioning.adminExtras(intent))
        setResult(RESULT_OK)
        finish()
    }
}

/**
 * PROVISIONING_SUCCESSFUL: shown after provisioning on Android 10 and 11. Any app can start this
 * activity, so its intent extras are ignored: the admin extras arrive through [NovrinAdminReceiver].
 */
class ProvisioningSuccessActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Provisioning.onProvisioned(this, adminExtras = null)
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }
}
