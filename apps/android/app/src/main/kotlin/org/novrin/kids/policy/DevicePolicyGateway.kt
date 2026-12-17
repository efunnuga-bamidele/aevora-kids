package org.novrin.kids.policy

/** The few DevicePolicyManager / PackageManager calls the app makes, behind an interface so they can be faked in tests. */
interface DevicePolicyGateway {
    val isDeviceOwner: Boolean

    fun setUninstallBlocked(blocked: Boolean)

    /** Stops the user force-stopping or clearing this app from Settings (API 30+; a no-op below). */
    fun setUserControlDisabled(disabled: Boolean)

    fun isUninstallBlocked(): Boolean

    fun addUserRestriction(restriction: String)

    fun clearUserRestriction(restriction: String)

    /** Restrictions this admin has set. */
    fun userRestrictions(): Set<String>

    fun lockNow()

    /** Returns the packages that could not be changed. */
    fun setPackagesSuspended(packages: Set<String>, suspended: Boolean): Set<String>

    /** Installed packages that are suspended right now. Only this Device Owner suspends apps, so these are ours to release. */
    fun suspendedPackages(): Set<String>

    fun grantRuntimePermission(permission: String): Boolean

    /** Hands [permission] back to the user (grant state default), undoing [grantRuntimePermission]. */
    fun resetRuntimePermission(permission: String)

    /** Gives up Device Owner for good (`clearDeviceOwnerApp`); every policy call fails afterwards. */
    fun clearDeviceOwner()

    /**
     * Makes this app the always-on VPN without lockdown (the data firewall), or clears it. Setting it again restarts
     * the VPN service, which is how a background job starts it.
     */
    fun setAlwaysOnVpn(enabled: Boolean)

    /** Packages with a launcher icon. */
    fun launchablePackages(): Set<String>

    /** Every installed package, hidden ones included: an install approval's snapshot ([org.novrin.kids.store.Settings.installApprovedSnapshot]). */
    fun installedPackages(): Set<String>

    /** Packages never suspended; see [ExemptPackages]. */
    fun alwaysAllowedPackages(): Set<String>

    // Device controls (DeviceControls.kt).

    fun setCameraDisabled(disabled: Boolean)

    /** The Private DNS host when the global mode is a specified host; null for any other mode. */
    fun privateDnsHost(): String?

    /** Sets Private DNS to [host], or to opportunistic (automatic) when null. Returns the DevicePolicyManager result code. */
    fun setPrivateDnsHost(host: String?): Int

    /** Returns false if the package is not installed or could not be changed. */
    fun setApplicationHidden(pkg: String, hidden: Boolean): Boolean

    /** Installed packages hidden right now (hidden ones included in the scan). Only this Device Owner hides apps. */
    fun hiddenPackages(): Set<String>

    /** Installed packages blocked from uninstall right now (hidden ones included). Only this Device Owner blocks them. */
    fun uninstallBlockedPackages(): Set<String>

    /** Uninstall blocking for another package (this app's own is [setUninstallBlocked]). */
    fun setPackageUninstallBlocked(pkg: String, blocked: Boolean)

    /** Facts for the never-touch rule ([NeverTouch]). */
    fun neverTouchFacts(): NeverTouchFacts

    /** Turns location on or off (API 30+; a no-op below). */
    fun setLocationEnabled(enabled: Boolean)

    fun isLocationEnabled(): Boolean
}
