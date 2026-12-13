package org.novrin.kids.admin

import android.app.admin.DeviceAdminReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent

class NovrinAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) = Provisioning.onProvisioned(context, null)

    /** Android 10 and 11 deliver the end of QR provisioning here (with the admin extras). Only the system can send it (BIND_DEVICE_ADMIN). */
    override fun onProfileProvisioningComplete(context: Context, intent: Intent) =
        Provisioning.onProvisioned(context, Provisioning.adminExtras(intent))

    companion object {
        fun component(context: Context) = ComponentName(context.applicationContext, NovrinAdminReceiver::class.java)
    }
}
