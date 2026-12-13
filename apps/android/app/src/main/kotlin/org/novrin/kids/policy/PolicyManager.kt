package org.novrin.kids.policy

import android.Manifest
import org.novrin.kids.store.Settings
import org.novrin.kids.sync.Clock

/** What an SMS command can make the device do. */
interface DeviceActions {
    fun lock()

    fun unlock()

    fun startBedtime()
}

/**
 * Applies the Device Owner protections (PLAN.md 7.4). Every method is a no-op unless the app is
 * Device Owner, so nothing is applied on a phone that was not provisioned.
 */
class PolicyManager(
    private val dpm: DevicePolicyGateway,
    private val settings: Settings,
    private val clock: Clock = Clock(System::currentTimeMillis),
) : DeviceActions {

    val isDeviceOwner: Boolean get() = dpm.isDeviceOwner

    /**
     * Blocks uninstall and sets or clears each restriction per its flag; in setup mode the restrictions in
     * [Protection.LIFTED_IN_SETUP_MODE] are cleared whatever their flag. A setup mode seen over is forgotten
     * ([Settings.forgetEndedSetupMode]). Returns false if not Device Owner.
     */
    fun applyProtections(): Boolean {
        if (!dpm.isDeviceOwner) return false
        dpm.setUninstallBlocked(true)
        val now = clock.nowMillis()
        val setupMode = settings.isSetupMode(now)
        settings.forgetEndedSetupMode(now)
        for (p in Protection.entries) {
            val on = settings.isEnabled(p) && !(setupMode && p in Protection.LIFTED_IN_SETUP_MODE)
            if (on) dpm.addUserRestriction(p.restriction) else dpm.clearUserRestriction(p.restriction)
        }
        dpm.setUserControlDisabled(settings.isEnabled(Protection.APPS_CONTROL))
        return true
    }

    /** Lets the SMS receiver work without asking the child. */
    fun grantSmsPermission(): Boolean = dpm.isDeviceOwner && dpm.grantRuntimePermission(Manifest.permission.RECEIVE_SMS)

    fun activeProtections(): Set<Protection> {
        if (!dpm.isDeviceOwner) return emptySet()
        val set = dpm.userRestrictions()
        return Protection.entries.filter { it.restriction in set }.toSet()
    }

    fun isUninstallBlocked(): Boolean = dpm.isDeviceOwner && dpm.isUninstallBlocked()

    fun lockNow() {
        if (dpm.isDeviceOwner) dpm.lockNow()
    }

    /** Returns the packages that could not be changed (all of them when not Device Owner). */
    fun setPackagesSuspended(packages: Set<String>, suspended: Boolean): Set<String> {
        if (!dpm.isDeviceOwner) return packages
        return dpm.setPackagesSuspended(packages, suspended)
    }

    /** Suspends every launchable app except those in [ExemptPackages], then locks the screen. */
    override fun lock() {
        if (suspendApps()) settings.locked = true
    }

    /**
     * Releases every app that is suspended on the phone, not only the ones recorded in [Settings]: if that
     * record is lost, the phone must still unlock (factory reset is blocked, so nothing else would).
     */
    override fun unlock() {
        settings.locked = false
        settings.bedtime = false
        if (!dpm.isDeviceOwner) return
        val held = dpm.suspendedPackages() + settings.suspendedPackages
        val failed = dpm.setPackagesSuspended(held, false)
        settings.suspendedPackages = failed
    }

    // TODO(slice: study UI + schedules): bedtime should end on its own at the scheduled wake time.
    override fun startBedtime() {
        if (suspendApps()) settings.bedtime = true
    }

    /** Returns false, changing nothing, when not Device Owner. */
    private fun suspendApps(): Boolean {
        if (!dpm.isDeviceOwner) return false
        val targets = dpm.launchablePackages() - dpm.alwaysAllowedPackages()
        val failed = dpm.setPackagesSuspended(targets, true)
        settings.suspendedPackages = settings.suspendedPackages + (targets - failed)
        dpm.lockNow()
        return true
    }
}
