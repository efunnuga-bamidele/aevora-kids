package org.aevora.kids.admin

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

class AevoraAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) = Provisioning.onProvisioned(context, null)

    /** Android 10 and 11 deliver the end of QR provisioning here (with the admin extras). */
    override fun onProfileProvisioningComplete(context: Context, intent: Intent) =
        Provisioning.onProvisioned(context, intent)

    companion object {
        fun component(context: Context) = ComponentName(context.applicationContext, AevoraAdminReceiver::class.java)
    }
}
