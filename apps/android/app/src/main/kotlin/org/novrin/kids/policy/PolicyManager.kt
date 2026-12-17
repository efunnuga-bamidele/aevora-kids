package org.novrin.kids.policy

import android.Manifest
import android.os.UserManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import org.novrin.kids.data.DataDecisions
import org.novrin.kids.rules.ScheduleDecision
import org.novrin.kids.rules.ScheduleMode
import org.novrin.kids.rules.ScheduleRuleSet
import org.novrin.kids.rules.ScheduleState
import org.novrin.kids.rules.Schedules
import org.novrin.kids.store.Settings
import org.novrin.kids.store.StoreUnreadableException
import org.novrin.kids.sync.Clock
import java.time.Instant
import java.time.LocalDateTime

/** What an SMS command can make the device do. */
interface DeviceActions {
    fun lock()

    fun unlock()

    fun startBedtime()

    /** Ends a BEDTIME command early (a signed `bedtime` with `on` false). */
    fun endBedtime()

    /** `BONUS N`: adds [minutes] to today's fun allowance (SHARED_RULES.md 4.5). */
    fun addBonus(minutes: Int)
}

/**
 * What the child's status screen shows, and when the schedule must be evaluated again. Times are Africa/Lagos.
 * [funMinutesLeft] is null when fun time is unlimited; [funMeasured] is false when the phone has no usage access.
 */
data class ScheduleStatus(
    val mode: ScheduleMode,
    val funMinutesLeft: Int?,
    val nextBoundary: LocalDateTime,
    val funMeasured: Boolean = true,
)

/**
 * The one process-wide lock over the app suspension owners' records ([Settings.suspendedPackages],
 * [Settings.controlsSuspended], [Settings.scheduleSuspended]) and the phone's suspended apps: every read-modify-write of
 * them (schedule, device controls, LOCK/UNLOCK/BEDTIME, release) holds it, so an app is never left suspended with no
 * owner. Nothing waits on another thread while holding it (the blocking Private DNS step runs after it is let go).
 */
internal object PolicyLock

/** When the schedule's decisions can next change on their own (SHARED_RULES.md 4). */
object ScheduleTiming {
    /** The earliest after [now] of: the current slot's end, [bedtimeUntil], the next slot start, the next local midnight. */
    fun nextBoundary(rules: ScheduleRuleSet, bedtimeUntil: LocalDateTime?, now: LocalDateTime): LocalDateTime {
        val endsAt = Schedules.modeAt(rules.slots, now).second
        val starts = rules.slots.flatMap { slot ->
            (0L..1L).map { now.toLocalDate().plusDays(it) }.filter { it.dayOfWeek.value in slot.days }.map { it.atTime(slot.from) }
        }
        val midnight = now.toLocalDate().plusDays(1).atStartOfDay()
        return (listOfNotNull(endsAt, bedtimeUntil) + starts + midnight).filter { it > now }.min()
    }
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
    /** Measures today's fun minutes before each schedule evaluation; null keeps the last measure ([Settings.funMinutesUsed]). */
    private val usage: UsageSource? = null,
    /** Told every [applySchedule] result: the phone arms its boundary alarm and fun-time tick from it. */
    private val onScheduleApplied: (ScheduleStatus) -> Unit = {},
) : DeviceActions {

    /** The last [applySchedule] result in this instance, for the status screen. */
    var scheduleStatus: ScheduleStatus? = null
        private set

    val isDeviceOwner: Boolean get() = dpm.isDeviceOwner

    /**
     * Blocks uninstall and sets or clears each restriction per its flag; in setup mode the restrictions in
     * [Protection.LIFTED_IN_SETUP_MODE] are cleared whatever their flag, and while a parent's install approval is open
     * ([Settings.isInstallApproved]) [Protection.INSTALL_APPS] is. A setup mode or approval seen over is forgotten
     * ([Settings.forgetEndedSetupMode], [Settings.forgetEndedInstallApproval]), and an approval ends once a new app is
     * installed ([endInstallApprovalIfNewApp]). Returns false if not Device Owner.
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
        endInstallApprovalIfNewApp(now)
        val installApproved = settings.isInstallApproved(now)
        settings.forgetEndedInstallApproval(now)
        for (p in Protection.entries) {
            val on = settings.isEnabled(p) && !(setupMode && p in Protection.LIFTED_IN_SETUP_MODE) &&
                !(installApproved && p == Protection.INSTALL_APPS)
            if (on) dpm.addUserRestriction(p.restriction) else dpm.clearUserRestriction(p.restriction)
        }
        dpm.setUserControlDisabled(settings.isEnabled(Protection.APPS_CONTROL))
        val privateDns = synchronized(PolicyLock) {
            if (isReleased()) return false // a release ran meanwhile
            try { migrateLegacyBedtime() } catch (e: RuntimeException) { PolicyLog.info("bedtime migration: $e") }
            val dns = applyDeviceControls()
            try {
                applySchedule()
            } catch (e: RuntimeException) {
                PolicyLog.info("schedule: $e")
            }
            dns
        }
        privateDns?.let { step ->
            try { runPrivateDns(step) } catch (e: RuntimeException) { PolicyLog.info("private DNS: $e") }
        }
        return true
    }

    /**
     * Ends an open install approval if a new app (not Novrin) was installed since it opened ([Settings.endInstallApprovalIfNewApp]):
     * the backstop for the package receiver, which only runs while the process lives. A package list that cannot be
     * read ends it too (fail closed). Returns whether it ended one.
     */
    fun endInstallApprovalIfNewApp(now: Long = clock.nowMillis()): Boolean {
        if (!settings.isInstallApproved(now)) return false
        val installed = try {
            dpm.installedPackages()
        } catch (e: RuntimeException) {
            PolicyLog.info("installed packages: $e")
            null
        }
        if (installed != null) return settings.endInstallApprovalIfNewApp(installed, now)
        settings.endInstallApproval()
        return true
    }

    /**
     * v0.2.8's BEDTIME (the `bedtime` flag, its apps held in [Settings.suspendedPackages]) has no end this version knows
     * of: on the first run it is ended the way UNLOCK ends it, unless the phone is locked (then UNLOCK will). The flag is
     * deleted either way, so this runs once.
     */
    private fun migrateLegacyBedtime() {
        val legacy = settings.legacyBedtime ?: return
        if (legacy && !settings.locked) releaseLockApps()
        settings.forgetLegacyBedtime()
    }

    /** Now in Africa/Lagos, the schedule's time zone. */
    private fun lagosNow(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(clock.nowMillis()), DataDecisions.LAGOS)

    /** The schedule part of the cached `rule_set` (an array with the child's row, or that row alone); defaults if none. */
    private fun scheduleRules(): ScheduleRuleSet {
        val json = settings.cachedRules("rule_set") ?: return ScheduleRuleSet()
        val row = runCatching { (Json.parseToJsonElement(json) as? JsonArray)?.firstOrNull()?.toString() }.getOrNull() ?: json
        return Schedules.parse(row)
    }

    /**
     * Enforces the schedule (SHARED_RULES.md 4.3): every launchable app and every categorised one is decided, the
     * blocked ones suspended and recorded in [Settings.scheduleSuspended]. Apps [NeverTouch] protects (this app, the
     * always-allowed ones, system essentials) are always allowed, whatever their category. Each suspension owner (LOCK's
     * [Settings.suspendedPackages], the parent's [Settings.controlsSuspended], this) records its own packages, and an app
     * is released only when no other owner holds it. A BEDTIME command that has ended is cleared here. Fun minutes used
     * are [Settings.funMinutesUsed], as last measured. Null, changing nothing, when not Device Owner or released.
     */
    fun applySchedule(): ScheduleStatus? {
        synchronized(PolicyLock) {
            if (!dpm.isDeviceOwner || isReleased()) return null
            val now = lagosNow()
            if (settings.bedtimeUntil?.let { it <= now } == true) settings.bedtimeUntil = null
            val rules = scheduleRules()
            val today = now.toLocalDate()
            val never = NeverTouch(DeviceControls.SELF, dpm.alwaysAllowedPackages(), dpm.neverTouchFacts())
            val measured = usage?.let { measureFunMinutes(it, rules, never, now) } ?: true
            // LOCK suspends with its own record, so it is left out here.
            val state = ScheduleState(
                bedtimeUntil = settings.bedtimeUntil,
                bonusMinutesToday = settings.funBonusMinutes(today),
                funMinutesUsedToday = settings.funMinutesUsed(today),
            )
            val blocked = (dpm.launchablePackages() + rules.appCategories.keys).filter {
                Schedules.decide(rules, it, !never.allows(it), now, state).decision == ScheduleDecision.Decision.BLOCK
            }.toSet()
            // Not installed (a category for an app not on this phone) or refused: not recorded.
            val failed = dpm.setPackagesSuspended(blocked, true)
            val others = settings.suspendedPackages + settings.controlsSuspended
            val stuck = dpm.setPackagesSuspended(settings.scheduleSuspended - blocked - others, false)
            settings.scheduleSuspended = (blocked - failed) + stuck
            val shown = Schedules.decide(rules, "", false, now, state) // an unlisted (fun) app: the mode and fun time left
            val status = ScheduleStatus(shown.mode, shown.funMinutesLeft, ScheduleTiming.nextBoundary(rules, settings.bedtimeUntil, now), measured)
            scheduleStatus = status
            try { onScheduleApplied(status) } catch (e: RuntimeException) { PolicyLog.info("schedule timers: $e") }
            return status
        }
    }

    /**
     * Stores today's fun minutes used ([FunUsage.minutesUsed] since Lagos midnight). When the phone will not say (no usage
     * access), the last measure stands: 0 on a day with none. Returns false then.
     */
    private fun measureFunMinutes(usage: UsageSource, rules: ScheduleRuleSet, never: NeverTouch, now: LocalDateTime): Boolean {
        val from = now.toLocalDate().atStartOfDay(DataDecisions.LAGOS).toInstant().toEpochMilli()
        val to = clock.nowMillis()
        val events = usage.events(from, to) ?: return false
        val used = FunUsage.minutesUsed(events, from, to, rules.appCategories) { !never.allows(it) }
        if (used != settings.funMinutesUsed(now.toLocalDate())) settings.setFunMinutesUsed(now.toLocalDate(), used)
        return true
    }

    /**
     * The parent's app and device controls from the cached rules; skipped while the store cannot be read. Never throws,
     * so the caller's next steps (sync, SMS grant) always run. The blocking Private DNS step is returned, not run, so the
     * caller runs it once [PolicyLock] is let go.
     */
    private fun applyDeviceControls(): (() -> Unit)? {
        var privateDns: (() -> Unit)? = null
        try {
            DeviceControlsApplier(dpm, settings, { privateDns = it }, clock).apply(DeviceControls.parse(settings.cachedRules("rule_set")))
        } catch (e: RuntimeException) {
            // Unreadable store: nothing is known of the controls; the restrictions above already fail closed.
            PolicyLog.info("device controls: $e")
        }
        return privateDns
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
        // Marked released above, so no schedule or LOCK that waits for the lock suspends anything after this.
        synchronized(PolicyLock) {
            step("release apps") {
                val recorded = try { settings.suspendedPackages + settings.controlsSuspended + settings.scheduleSuspended } catch (e: StoreUnreadableException) { emptySet() }
                val held = dpm.suspendedPackages() + recorded
                val stuck = dpm.setPackagesSuspended(held, false)
                if (stuck.isNotEmpty()) failed += "release apps: still suspended $stuck"
            }
            step("forget lock") {
                settings.locked = false
                settings.suspendedPackages = emptySet()
                settings.controlsSuspended = emptySet()
            }
            step("forget schedule") { settings.forgetSchedule() }
        }
        step("forget phone setup") { settings.forgetPhoneSetup() }
        step("turn location back off") {
            if (settings.locationTurnedOn) {
                dpm.setLocationEnabled(false)
                settings.locationTurnedOn = false
            }
        }
        step("hand back SMS permission") { dpm.resetRuntimePermission(Manifest.permission.RECEIVE_SMS) }
        step("hand back SMS send permission") { dpm.resetRuntimePermission(Manifest.permission.SEND_SMS) }
        step("hand back notification permission") { dpm.resetRuntimePermission(Manifest.permission.POST_NOTIFICATIONS) }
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

    /** Lets the SMS receiver work, and send STATUS replies and tamper alerts, without asking the child. */
    fun grantSmsPermission(): Boolean {
        if (!dpm.isDeviceOwner) return false
        val receive = dpm.grantRuntimePermission(Manifest.permission.RECEIVE_SMS)
        dpm.grantRuntimePermission(Manifest.permission.SEND_SMS)
        return receive
    }

    /** Lets the mobile-data warnings show without asking the child (Android 13 and later; the gateway skips older ones). */
    fun grantNotificationPermission(): Boolean =
        dpm.isDeviceOwner && dpm.grantRuntimePermission(Manifest.permission.POST_NOTIFICATIONS)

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
        synchronized(PolicyLock) {
            if (suspendApps()) settings.locked = true
        }
    }

    /**
     * Ends LOCK and a BEDTIME command. Releases every app that is suspended on the phone, not only the ones recorded in
     * [Settings]: if that record is lost, the phone must still unlock (factory reset is blocked, so nothing else would).
     * Apps the parent turned off ([Settings.controlsSuspended]) and those the schedule blocks now stay suspended.
     */
    override fun unlock() {
        synchronized(PolicyLock) {
            settings.locked = false
            settings.bedtimeUntil = null
            if (!dpm.isDeviceOwner) return
            releaseLockApps()
        }
    }

    /** UNLOCK's release of LOCK's apps ([Settings.suspendedPackages]); the other owners' stay suspended. */
    private fun releaseLockApps() {
        // First, so the schedule records what it blocks now before LOCK lets go.
        try { applySchedule() } catch (e: RuntimeException) { PolicyLog.info("schedule: $e") }
        val held = dpm.suspendedPackages() + settings.suspendedPackages - settings.controlsSuspended - settings.scheduleSuspended
        val failed = dpm.setPackagesSuspended(held, false)
        settings.suspendedPackages = failed
    }

    /** SHARED_RULES.md 4.4: bedtime until the end of the bedtime slot in force or within 12 hours, else 06:00; it ends by itself then. */
    override fun startBedtime() {
        synchronized(PolicyLock) {
            if (!dpm.isDeviceOwner) return
            settings.bedtimeUntil = Schedules.bedtimeUntil(scheduleRules().slots, lagosNow())
            // The screen locks even if the schedule cannot be applied.
            try { applySchedule() } catch (e: RuntimeException) { PolicyLog.info("schedule: $e") }
            dpm.lockNow()
        }
    }

    override fun endBedtime() {
        synchronized(PolicyLock) {
            settings.bedtimeUntil = null
            applySchedule()
        }
    }

    override fun addBonus(minutes: Int) {
        synchronized(PolicyLock) {
            settings.addFunBonus(lagosNow().toLocalDate(), minutes)
            applySchedule()
        }
    }

    /** Returns false, changing nothing, when not Device Owner. */
    private fun suspendApps(): Boolean {
        if (!dpm.isDeviceOwner || isReleased()) return false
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
