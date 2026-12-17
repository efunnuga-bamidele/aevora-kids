package org.novrin.kids.policy

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Telephony
import android.telecom.TelecomManager
import android.util.Log
import org.novrin.kids.admin.NovrinAdminReceiver

class AndroidDevicePolicyGateway(context: Context) : DevicePolicyGateway, PackageSource {
    private val app = context.applicationContext
    private val dpm = app.getSystemService(DevicePolicyManager::class.java)
    private val pm = app.packageManager
    private val admin = NovrinAdminReceiver.component(app)
    override val self: String = app.packageName

    override val isDeviceOwner: Boolean get() = dpm.isDeviceOwnerApp(self)

    override fun setUninstallBlocked(blocked: Boolean) = dpm.setUninstallBlocked(admin, self, blocked)

    override fun setUserControlDisabled(disabled: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        dpm.setUserControlDisabledPackages(admin, if (disabled) listOf(self) else emptyList())
    }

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

    override fun suspendedPackages(): Set<String> {
        @Suppress("DEPRECATION") // the flags overload needs API 33; minSdk is 29
        val installed = pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS)
        return installed.map { it.packageName }.filter { isSuspended(it) }.toSet()
    }

    private fun isSuspended(pkg: String): Boolean = try {
        dpm.isPackageSuspended(admin, pkg)
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    override fun grantRuntimePermission(permission: String): Boolean {
        if (isBeforeNotificationPermission(permission)) return true // nothing to grant: always allowed there
        val granted = dpm.setPermissionGrantState(admin, self, permission, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
        if (!granted) Log.w(TAG, "could not grant $permission")
        return granted
    }

    override fun resetRuntimePermission(permission: String) {
        if (isBeforeNotificationPermission(permission)) return
        dpm.setPermissionGrantState(admin, self, permission, DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT)
    }

    private fun isBeforeNotificationPermission(permission: String) =
        permission == android.Manifest.permission.POST_NOTIFICATIONS && android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU

    @Suppress("DEPRECATION") // still the only way for a Device Owner to step down on its own
    override fun clearDeviceOwner() = dpm.clearDeviceOwnerApp(self)

    // lockdownEnabled = false: lockdown would cut every app off while the firewall has nothing to block.
    override fun setAlwaysOnVpn(enabled: Boolean) = dpm.setAlwaysOnVpnPackage(admin, if (enabled) self else null, false)

    override fun launchablePackages(): Set<String> =
        handlers(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_ALL)

    override fun alwaysAllowedPackages(): Set<String> = ExemptPackages.build(this)

    override fun setCameraDisabled(disabled: Boolean) = dpm.setCameraDisabled(admin, disabled)

    override fun privateDnsHost(): String? =
        if (dpm.getGlobalPrivateDnsMode(admin) == DevicePolicyManager.PRIVATE_DNS_MODE_PROVIDER_HOSTNAME) dpm.getGlobalPrivateDnsHost(admin) else null

    // Can take seconds (the host is checked), so only called when the mode must change.
    override fun setPrivateDnsHost(host: String?): Int {
        val result = if (host != null) dpm.setGlobalPrivateDnsModeSpecifiedHost(admin, host) else dpm.setGlobalPrivateDnsModeOpportunistic(admin)
        Log.i(TAG, "private DNS ${host ?: "automatic"}: result $result")
        return result
    }

    override fun setApplicationHidden(pkg: String, hidden: Boolean): Boolean = dpm.setApplicationHidden(admin, pkg, hidden)

    override fun setPackageUninstallBlocked(pkg: String, blocked: Boolean) = dpm.setUninstallBlocked(admin, pkg, blocked)

    override fun installedPackages(): Set<String> = allPackages().toSet()

    override fun hiddenPackages(): Set<String> = allPackages().filter { dpm.isApplicationHidden(admin, it) }.toSet()

    override fun uninstallBlockedPackages(): Set<String> = allPackages().filter { dpm.isUninstallBlocked(admin, it) }.toSet()

    // MATCH_UNINSTALLED_PACKAGES: a hidden app counts as uninstalled and would otherwise be missed.
    private fun allPackages(): List<String> {
        @Suppress("DEPRECATION") // the flags overload needs API 33; minSdk is 29
        val all = pm.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS)
        return all.map { it.packageName }
    }

    // MATCH_UNINSTALLED_PACKAGES: hidden apps too, both sides alike, so hiding an app never changes how it is judged.
    override fun neverTouchFacts(): NeverTouchFacts {
        val hiddenToo = PackageManager.MATCH_UNINSTALLED_PACKAGES or PackageManager.MATCH_DISABLED_COMPONENTS
        val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        @Suppress("DEPRECATION") // the flags overload needs API 33; minSdk is 29
        val system = pm.getInstalledApplications(hiddenToo).filter { (it.flags and systemFlags) != 0 }.map { it.packageName }.toSet()
        val launchable = handlers(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_ALL or hiddenToo)
        val roles = handlers(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY) +
            handlers(Intent(android.provider.Settings.ACTION_SETTINGS), PackageManager.MATCH_DEFAULT_ONLY) +
            handlers(Intent(Intent.ACTION_VIEW).setDataAndType(android.net.Uri.parse("content://x/a.apk"), "application/vnd.android.package-archive"), PackageManager.MATCH_DEFAULT_ONLY) +
            handlers(Intent("android.intent.action.MANAGE_PERMISSIONS"), PackageManager.MATCH_DEFAULT_ONLY)
        return NeverTouchFacts(system, launchable, roles)
    }

    override fun setLocationEnabled(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) dpm.setLocationEnabled(admin, enabled)
    }

    override fun isLocationEnabled(): Boolean = app.getSystemService(LocationManager::class.java)?.isLocationEnabled == true

    override fun defaultDialer(): String? = app.getSystemService(TelecomManager::class.java)?.defaultDialerPackage

    override fun defaultSms(): String? = Telephony.Sms.getDefaultSmsPackage(app)

    // Only preinstalled (system) handlers are exempt: otherwise any app could stay usable during LOCK and
    // BEDTIME just by declaring an alarm or contacts intent filter.
    override fun alarmApps(): Set<String> =
        systemHandlers(Intent(AlarmClock.ACTION_SET_ALARM), PackageManager.MATCH_DEFAULT_ONLY) +
            systemHandlers(Intent(AlarmClock.ACTION_SHOW_ALARMS), PackageManager.MATCH_DEFAULT_ONLY)

    override fun contactsApps(): Set<String> = systemHandlers(
        // The explicit type spares a provider lookup, which package visibility could hide.
        Intent(Intent.ACTION_VIEW).setDataAndType(ContactsContract.Contacts.CONTENT_URI, ContactsContract.Contacts.CONTENT_TYPE),
        PackageManager.MATCH_DEFAULT_ONLY,
    )

    private fun systemHandlers(intent: Intent, flags: Int): Set<String> {
        @Suppress("DEPRECATION") // the flags overload needs API 33; minSdk is 29
        val found = pm.queryIntentActivities(intent, flags)
        val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        return found.filter { (it.activityInfo.applicationInfo.flags and systemFlags) != 0 }
            .map { it.activityInfo.packageName }.toSet()
    }

    private fun handlers(intent: Intent, flags: Int): Set<String> {
        @Suppress("DEPRECATION") // the flags overload needs API 33; minSdk is 29
        val found = pm.queryIntentActivities(intent, flags)
        return found.map { it.activityInfo.packageName }.toSet()
    }

    private companion object {
        const val TAG = "NovrinPolicy"
    }
}
