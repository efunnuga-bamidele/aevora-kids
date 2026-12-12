package org.aevora.kids.policy

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import android.telecom.TelecomManager
import org.aevora.kids.admin.AevoraAdminReceiver

class AndroidDevicePolicyGateway(context: Context) : DevicePolicyGateway {
    private val app = context.applicationContext
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)
    private val admin = AevoraAdminReceiver.component(app)
    private val self = app.packageName

    override val isDeviceOwner: Boolean get() = dpm.isDeviceOwnerApp(self)

    override fun setUninstallBlocked(blocked: Boolean) = dpm.setUninstallBlocked(admin, self, blocked)

    override fun isUninstallBlocked(): Boolean = dpm.isUninstallBlocked(admin, self)

    override fun addUserRestriction(restriction: String) = dpm.addUserRestriction(admin, restriction)

    override fun clearUserRestriction(restriction: String) = dpm.clearUserRestriction(admin, restriction)

    override fun userRestrictions(): Set<String> {
        val b = dpm.getUserRestrictions(admin)
        return b.keySet().filter { b.getBoolean(it) }.toSet()
    }

    override fun lockNow() = dpm.lockNow()

    override fun setPackagesSuspended(packages: Set<String>, suspended: Boolean): Set<String> {
        if (packages.isEmpty()) return emptySet()
        return dpm.setPackagesSuspended(admin, packages.toTypedArray(), suspended).toSet()
    }

    override fun grantRuntimePermission(permission: String): Boolean =
        dpm.setPermissionGrantState(admin, self, permission, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)

    override fun launchablePackages(): Set<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION") // the flags overload needs API 33; minSdk is 29
        val found = app.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        return found.map { it.activityInfo.packageName }.toSet()
    }

    override fun alwaysAllowedPackages(): Set<String> = setOfNotNull(
        self,
        app.getSystemService(TelecomManager::class.java)?.defaultDialerPackage,
        Telephony.Sms.getDefaultSmsPackage(app),
    )
}
