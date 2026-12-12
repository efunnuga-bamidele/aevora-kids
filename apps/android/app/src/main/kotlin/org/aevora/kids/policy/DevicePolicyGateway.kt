package org.aevora.kids.policy

/** The few DevicePolicyManager / PackageManager calls the app makes, behind an interface so they can be faked in tests. */
interface DevicePolicyGateway {
    val isDeviceOwner: Boolean

    fun setUninstallBlocked(blocked: Boolean)

    fun isUninstallBlocked(): Boolean

    fun addUserRestriction(restriction: String)

    fun clearUserRestriction(restriction: String)

    /** Restrictions this admin has set. */
    fun userRestrictions(): Set<String>

    fun lockNow()

    /** Returns the packages that could not be changed. */
    fun setPackagesSuspended(packages: Set<String>, suspended: Boolean): Set<String>

    fun grantRuntimePermission(permission: String): Boolean

    /** Packages with a launcher icon. */
    fun launchablePackages(): Set<String>

    /** Packages never suspended: this app, the default dialer and the default SMS app (calls and SMS stay allowed). */
    fun alwaysAllowedPackages(): Set<String>
}
