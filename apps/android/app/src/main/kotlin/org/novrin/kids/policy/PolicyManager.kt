package org.novrin.kids.policy

import android.Manifest
import android.os.UserManager
import org.novrin.kids.store.Settings
import org.novrin.kids.store.StoreUnreadableException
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
    /** Runs the blocking Private DNS step: off the main thread when called on it ([PrivateDnsThread]). */
    private val runPrivateDns: (() -> Unit) -> Unit = PrivateDnsThread::run,
) : DeviceActions {

    val isDeviceOwner: Boolean get() = dpm.isDeviceOwner

    /**
     * Blocks uninstall and sets or clears each restriction per its flag; in setup mode the restrictions in
     * [Protection.LIFTED_IN_SETUP_MODE] are cleared whatever their flag. A setup mode seen over is forgotten
     * ([Settings.forgetEndedSetupMode]). Returns false if not Device Owner.
     */
    fun applyProtections(): Boolean {
        if (!dpm.isDeviceOwner) return false
        // Released but still Device Owner (the release was cut short): finish it, never lock the phone again.
        if (isReleased()) {
            release()
            return false
        }
        dpm.setUninstallBlocked(true)
        val now = clock.nowMillis()
        val setupMode = settings.isSetupMode(now)
        settings.forgetEndedSetupMode(now)
        for (p in Protection.entries) {
            val on = settings.isEnabled(p) && !(setupMode && p in Protection.LIFTED_IN_SETUP_MODE)
            if (on) dpm.addUserRestriction(p.restriction) else dpm.clearUserRestriction(p.restriction)
        }
        dpm.setUserControlDisabled(settings.isEnabled(Protection.APPS_CONTROL))
        applyDeviceControls()
        return true
    }

    /**
     * The parent's app and device controls from the cached rules; skipped while the store cannot be read. Never throws,
     * so the caller's next steps (sync, SMS grant) always run.
     */
    private fun applyDeviceControls(): List<String> = try {
        DeviceControlsApplier(dpm, settings, runPrivateDns, clock).apply(DeviceControls.parse(settings.cachedRules("rule_set")))
    } catch (e: RuntimeException) {
        // Unreadable store: nothing is known of the controls; the restrictions above already fail closed.
        listOf("device controls: $e")
    }

    private fun isReleased(): Boolean = try {
        settings.released
    } catch (e: StoreUnreadableException) {
        false
    }

    /**
     * Removes Novrin's control so the phone is a normal phone again (the `release` command): marks [Settings.released],
     * clears every user restriction, allows uninstall and force stop, releases every suspended app, forgets the on-phone
     * setup's notes (its saved account list), hands the SMS
     * and location permissions back, then gives up Device Owner. Fail-safe: every step runs even when an earlier one throws, and
     * Device Owner is always cleared last. Returns the steps that failed, for the log.
     */
    fun release(): List<String> {
        val failed = mutableListOf<String>()
        fun step(name: String, block: () -> Unit) {
            try { block() } catch (e: RuntimeException) { failed += "$name: $e" }
        }
        step("mark released") { settings.released = true }
        val ours = try { dpm.userRestrictions() } catch (e: RuntimeException) { failed += "read restrictions: $e"; emptySet() }
        for (r in Protection.entries.map { it.restriction } + ours) step("clear $r") { dpm.clearUserRestriction(r) }
        step("stop data firewall") { dpm.setAlwaysOnVpn(false) }
        // A tunnel already up is closed by the Android caller (DataFirewall.release in SyncWorker): this class stays JVM-pure.
        step("clear ${UserManager.DISALLOW_CONFIG_VPN}") { dpm.clearUserRestriction(UserManager.DISALLOW_CONFIG_VPN) }
        step("allow uninstall") { dpm.setUninstallBlocked(false) }
        step("allow force stop") { dpm.setUserControlDisabled(false) }
        step("undo device controls") { failed += DeviceControlsApplier(dpm, settings).undo() }
        step("release apps") {
            val recorded = try { settings.suspendedPackages + settings.controlsSuspended } catch (e: StoreUnreadableException) { emptySet() }
            val held = dpm.suspendedPackages() + recorded
            val stuck = dpm.setPackagesSuspended(held, false)
            if (stuck.isNotEmpty()) failed += "release apps: still suspended $stuck"
        }
        step("forget lock") {
            settings.locked = false
            settings.bedtime = false
            settings.suspendedPackages = emptySet()
            settings.controlsSuspended = emptySet()
        }
        step("forget phone setup") { settings.forgetPhoneSetup() }
        step("turn location back off") {
            if (settings.locationTurnedOn) {
                dpm.setLocationEnabled(false)
                settings.locationTurnedOn = false
            }
        }
        step("hand back SMS permission") { dpm.resetRuntimePermission(Manifest.permission.RECEIVE_SMS) }
        for (perm in LOCATE_PERMISSIONS) step("hand back $perm") { dpm.resetRuntimePermission(perm) }
        step("clear Device Owner") { dpm.clearDeviceOwner() }
        return failed
    }

    /**
     * Makes the data firewall the always-on VPN (which grants its VPN consent) and stops the child changing VPNs; this
     * also (re)starts its service. False, changing nothing, when not Device Owner or released.
     */
    fun startDataFirewall(): Boolean {
        if (!dataFirewallAllowed) return false
        dpm.addUserRestriction(UserManager.DISALLOW_CONFIG_VPN)
        dpm.setAlwaysOnVpn(true)
        return true
    }

    /** Device Owner and not released: the data firewall may run. */
    val dataFirewallAllowed: Boolean get() = dpm.isDeviceOwner && !isReleased()

    /**
     * Turns location on for Locate; when it was off, records that Novrin turned it on ([Settings.locationTurnedOn]) so
     * [release] turns it back off, and only then.
     */
    fun turnOnLocation() {
        if (dpm.isLocationEnabled()) return
        settings.locationTurnedOn = true
        dpm.setLocationEnabled(true)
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
     * record is lost, the phone must still unlock (factory reset is blocked, so nothing else would). Apps the parent
     * turned off ([Settings.controlsSuspended]) stay suspended.
     */
    override fun unlock() {
        settings.locked = false
        settings.bedtime = false
        if (!dpm.isDeviceOwner) return
        val held = dpm.suspendedPackages() + settings.suspendedPackages - settings.controlsSuspended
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

    companion object {
        /** What Locate needs ([org.novrin.kids.sync.AndroidLocator]); background too, as the fix is taken in the sync worker. */
        val LOCATE_PERMISSIONS = listOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
    }
}

/** setGlobalPrivateDnsMode* is @WorkerThread: on the main thread it would throw (API 29) or stall for seconds (ANR). */
object PrivateDnsThread {
    private val executor = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Runs [block] here unless this is the main thread; then on a background thread, its failure logged. */
    fun run(block: () -> Unit) {
        val onMain = try { android.os.Looper.getMainLooper().isCurrentThread } catch (e: RuntimeException) { false } // JVM tests: stub
        if (!onMain) return block()
        executor.execute {
            try { block() } catch (e: RuntimeException) { android.util.Log.w("NovrinPolicy", "private DNS step failed", e) }
        }
    }
}
