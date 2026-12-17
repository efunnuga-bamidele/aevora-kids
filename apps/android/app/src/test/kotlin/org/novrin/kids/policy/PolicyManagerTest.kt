package org.novrin.kids.policy

import android.Manifest
import android.os.UserManager
import org.novrin.kids.store.Settings
import org.novrin.kids.testing.FakeGateway
import org.novrin.kids.testing.MemoryStore
import org.novrin.kids.testing.UnreadableStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PolicyManagerTest {
    /** An enrolled phone past its setup mode. */
    private val settings = Settings(MemoryStore()).apply { hotpSecret = ByteArray(20) }
    private val now = 1_800_000_000_000L
    private val lifted = setOf(UserManager.DISALLOW_DEBUGGING_FEATURES, UserManager.DISALLOW_MODIFY_ACCOUNTS)
    private val all = Protection.entries.map { it.restriction }.toSet()

    @Test
    fun `nothing is applied when the app is not Device Owner`() {
        val dpm = FakeGateway(isDeviceOwner = false)
        val policy = PolicyManager(dpm, settings)

        assertFalse(policy.applyProtections())
        assertFalse(policy.grantSmsPermission())
        policy.lock()
        policy.startBedtime()
        policy.lockNow()

        assertFalse(settings.locked)
        assertFalse(settings.bedtime)
        assertEquals(emptySet<String>(), dpm.restrictions)
        assertFalse(dpm.uninstallBlockedFlag)
        assertEquals(emptySet<String>(), dpm.suspended)
        assertEquals(emptySet<String>(), dpm.granted)
        assertEquals(0, dpm.lockCount)
        assertEquals(emptySet<Protection>(), policy.activeProtections())
    }

    @Test
    fun `Device Owner blocks uninstall and sets every restriction by default`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings)

        assertTrue(policy.applyProtections())
        assertTrue(policy.grantSmsPermission())

        assertTrue(dpm.uninstallBlockedFlag)
        assertTrue(dpm.userControlDisabledFlag)
        assertEquals(Protection.entries.map { it.restriction }.toSet(), dpm.restrictions)
        assertEquals(Protection.entries.toSet(), policy.activeProtections())
        assertEquals(setOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS), dpm.granted)
    }

    @Test
    fun `Device Owner grants the notification permission, so the data warnings can show, and release hands it back`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings)

        assertTrue(policy.grantNotificationPermission())
        assertEquals(setOf(Manifest.permission.POST_NOTIFICATIONS), dpm.granted)

        policy.release()
        assertEquals(emptySet<String>(), dpm.granted)
    }

    @Test
    fun `without Device Owner nothing grants the notification permission`() {
        val dpm = FakeGateway(isDeviceOwner = false)
        assertFalse(PolicyManager(dpm, settings).grantNotificationPermission())
        assertEquals(emptySet<String>(), dpm.granted)
    }

    @Test
    fun `a parent can relax one restriction`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings)
        policy.applyProtections()

        settings.setEnabled(Protection.DEBUGGING, false)
        policy.applyProtections()

        assertFalse(Protection.DEBUGGING.restriction in dpm.restrictions)
        assertTrue(Protection.FACTORY_RESET.restriction in dpm.restrictions)
        assertTrue(dpm.uninstallBlockedFlag)
    }

    @Test
    fun `LOCK suspends all but calls, SMS and this app, and UNLOCK releases them`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings)

        policy.lock()
        assertEquals(setOf("com.game", "com.video"), dpm.suspended)
        assertEquals(1, dpm.lockCount)
        assertTrue(settings.locked)

        policy.unlock()
        assertEquals(emptySet<String>(), dpm.suspended)
        assertEquals(emptySet<String>(), settings.suspendedPackages)
        assertFalse(settings.locked)
    }

    @Test
    fun `airplane mode and force stop are blocked by default`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        PolicyManager(dpm, settings).applyProtections()

        assertTrue(UserManager.DISALLOW_AIRPLANE_MODE in dpm.restrictions)
        assertTrue(UserManager.DISALLOW_APPS_CONTROL in dpm.restrictions)
    }

    @Test
    fun `relaxing apps control also lets the user force stop this app`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings)
        policy.applyProtections()

        settings.setEnabled(Protection.APPS_CONTROL, false)
        policy.applyProtections()

        assertFalse(UserManager.DISALLOW_APPS_CONTROL in dpm.restrictions)
        assertFalse(dpm.userControlDisabledFlag)
        assertTrue(UserManager.DISALLOW_AIRPLANE_MODE in dpm.restrictions)
    }

    @Test
    fun `UNLOCK releases every suspended app even when the stored list is lost`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        PolicyManager(dpm, settings).lock()
        assertEquals(setOf("com.game", "com.video"), dpm.suspended)

        val wiped = Settings(MemoryStore())
        PolicyManager(dpm, wiped).unlock()

        assertEquals(emptySet<String>(), dpm.suspended)
        assertEquals(emptySet<String>(), wiped.suspendedPackages)
    }

    @Test
    fun `packages the system refuses to suspend are not recorded as held`() {
        val dpm = FakeGateway(isDeviceOwner = true).apply { unsuspendable = setOf("com.video") }
        val policy = PolicyManager(dpm, settings)

        policy.lock()
        assertEquals(setOf("com.game"), settings.suspendedPackages)
        assertTrue(settings.locked)
    }

    @Test
    fun `before enrolment setup mode lifts USB debugging and account changes and keeps every other protection`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        PolicyManager(dpm, Settings(MemoryStore()), { now }).applyProtections()

        assertEquals(all - lifted, dpm.restrictions)
        assertTrue(dpm.uninstallBlockedFlag)
        assertTrue(dpm.userControlDisabledFlag)
    }

    @Test
    fun `setup mode lasts until its end time, then both are applied again`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        var clock = now
        val policy = PolicyManager(dpm, settings, { clock })
        settings.setupModeUntil = now + 60_000

        policy.applyProtections()
        assertEquals(all - lifted, dpm.restrictions)

        clock = now + 60_000
        policy.applyProtections()
        assertEquals(all, dpm.restrictions)
    }

    @Test
    fun `an expired setup mode applies both`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        settings.setupModeUntil = now - 1
        PolicyManager(dpm, settings, { now }).applyProtections()

        assertEquals(all, dpm.restrictions)
    }

    @Test
    fun `an end further ahead than the longest setup mode is ignored, so both are applied`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings, { now })

        // 240 minutes is the longest a command allows; 5 more minutes of margin still count.
        settings.setupModeUntil = now + 245 * 60_000L
        policy.applyProtections()
        assertEquals(all - lifted, dpm.restrictions)

        // Further ahead means the clock was set back after the command: never setup mode, and the end is forgotten.
        settings.setupModeUntil = now + 245 * 60_000L + 1
        policy.applyProtections()
        assertEquals(all, dpm.restrictions)
        assertEquals(0L, settings.setupModeUntil)

        settings.setupModeUntil = now + 24 * 60 * 60_000L
        policy.applyProtections()
        assertEquals(all, dpm.restrictions)
    }

    @Test
    fun `a setup mode seen over is forgotten, so setting the clock back does not bring it back`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        var clock = now
        val policy = PolicyManager(dpm, settings, { clock })
        settings.setupModeUntil = now + 60_000

        clock = now + 60_000
        policy.applyProtections()
        assertEquals(all, dpm.restrictions)
        assertEquals(0L, settings.setupModeUntil)

        clock = now
        policy.applyProtections()
        assertEquals(all, dpm.restrictions)
    }

    @Test
    fun `an unreadable store is never setup mode, so both are applied`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        PolicyManager(dpm, Settings(UnreadableStore()), { now }).applyProtections()

        assertEquals(all, dpm.restrictions)
    }

    @Test
    fun `an on-phone setup mode ends on time even before enrolment, and the QR setup mode does not`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val phone = Settings(MemoryStore()).apply { setupModeUntil = now + 60_000; setupModeEndsUnenrolled = true }
        var clock = now
        val policy = PolicyManager(dpm, phone, { clock })
        policy.applyProtections()
        assertEquals(all - lifted, dpm.restrictions)
        clock = now + 60_000
        policy.applyProtections()
        assertEquals(all, dpm.restrictions)
        assertFalse(phone.isSetupMode(clock))
        clock = now // the end is forgotten, the flag is not: a clock set back changes nothing
        assertFalse(phone.isSetupMode(clock))

        val qr = Settings(MemoryStore()) // not enrolled, no end set: setup mode until enrolment, as before
        assertTrue(qr.isSetupMode(now + 24 * 60 * 60_000L))
    }

    @Test
    fun `the saved account list is forgotten when setup mode ends and on release`() {
        val store = MemoryStore()
        val s = Settings(store).apply { hotpSecret = ByteArray(20); setupModeUntil = now + 60_000 }
        val notes = org.novrin.kids.setup.StoreSetupNotes(store)
        notes.savedAccounts = listOf(org.novrin.kids.setup.adb.AccountEntry("com.google", "mum@gmail.com"))
        var clock = now
        val policy = PolicyManager(FakeGateway(isDeviceOwner = true), s, { clock })
        policy.applyProtections()
        assertTrue(notes.savedAccounts != null)
        clock = now + 60_000
        policy.applyProtections()
        assertEquals(null, notes.savedAccounts)

        notes.savedAccounts = emptyList()
        notes.cleanupPending = true
        s.setupModeEndsUnenrolled = true
        policy.release()
        assertEquals(null, notes.savedAccounts)
        assertFalse(notes.cleanupPending)
        assertFalse(s.setupModeEndsUnenrolled)
    }

    @Test
    fun `the data firewall is made always-on with VPN changes blocked, and release undoes both`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings)

        assertTrue(policy.startDataFirewall())
        assertTrue(dpm.alwaysOnVpnSet)
        assertTrue(UserManager.DISALLOW_CONFIG_VPN in dpm.restrictions)

        policy.release()
        assertFalse(dpm.alwaysOnVpnSet)
        assertFalse(UserManager.DISALLOW_CONFIG_VPN in dpm.restrictions)
        assertTrue(dpm.log.indexOf("setAlwaysOnVpn") < dpm.log.indexOf("clearDeviceOwner"))
        assertFalse(policy.startDataFirewall()) // released: never again
    }

    @Test
    fun `release turns location back off only when Novrin turned it on`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings)
        policy.turnOnLocation()
        assertTrue(dpm.locationOn)
        policy.turnOnLocation() // already on: still ours to turn off
        policy.release()
        assertFalse(dpm.locationOn)
        assertTrue(dpm.log.lastIndexOf("setLocationEnabled") < dpm.log.indexOf("clearDeviceOwner"))
        assertFalse(settings.locationTurnedOn)

        val childsOwn = Settings(MemoryStore()).apply { hotpSecret = ByteArray(20) }
        val dpm2 = FakeGateway(isDeviceOwner = true).apply { locationOn = true }
        val policy2 = PolicyManager(dpm2, childsOwn)
        policy2.turnOnLocation()
        policy2.release()
        assertTrue(dpm2.locationOn)
        assertFalse("setLocationEnabled" in dpm2.log)
    }

    @Test
    fun `the data firewall is not started when not Device Owner`() {
        val dpm = FakeGateway(isDeviceOwner = false)
        assertFalse(PolicyManager(dpm, settings).startDataFirewall())
        assertFalse(dpm.alwaysOnVpnSet)
        assertEquals(emptySet<String>(), dpm.restrictions)
    }

    // ---------- install approvals (approve_install) ----------

    private val installs = UserManager.DISALLOW_INSTALL_APPS

    @Test
    fun `an install approval lifts only the install block until its end, then it is back and forgotten`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        var clock = now
        val policy = PolicyManager(dpm, settings, { clock })
        settings.openInstallApproval("Duolingo", 60, now, dpm.installed)

        policy.applyProtections()
        assertEquals(all - installs, dpm.restrictions)

        clock = now + 60 * 60_000L
        policy.applyProtections()
        assertEquals(all, dpm.restrictions)
        assertEquals(0L, settings.installApprovedUntil)
        assertEquals(null, settings.installApprovedApp)
        clock = now // a clock set back cannot reopen it
        policy.applyProtections()
        assertEquals(all, dpm.restrictions)
    }

    @Test
    fun `an approval end further ahead than the longest approval is ignored`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        settings.installApprovedUntil = now + 245 * 60_000L + 1
        PolicyManager(dpm, settings, { now }).applyProtections()
        assertEquals(all, dpm.restrictions)
    }

    @Test
    fun `the first new app installed ends the approval, an update or Novrin itself does not`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings, { now })
        settings.openInstallApproval("Duolingo", 60, now, dpm.installed)
        assertFalse(settings.endInstallApprovalAfterInstall("org.novrin.kids", now))
        policy.applyProtections()
        assertEquals(all - installs, dpm.restrictions)

        assertTrue(settings.endInstallApprovalAfterInstall("com.duolingo", now))
        policy.applyProtections()
        assertEquals(all, dpm.restrictions)
        assertFalse(settings.endInstallApprovalAfterInstall("com.other", now))
    }

    @Test
    fun `the parent's own installs setting still wins over an ended approval`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        settings.setEnabled(Protection.INSTALL_APPS, false) // installs = store
        settings.installApprovedUntil = now - 1
        PolicyManager(dpm, settings, { now }).applyProtections()
        assertEquals(all - installs, dpm.restrictions)
    }

    @Test
    fun `a new app found on a re-apply ends the approval without the package receiver`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        dpm.installed += setOf("com.android.chrome", "org.novrin.kids")
        val policy = PolicyManager(dpm, settings, { now })
        settings.openInstallApproval("Duolingo", 60, now, dpm.installed)

        dpm.installed -= "com.android.chrome" // removed, not new
        dpm.installed += "org.novrin.kids"
        policy.applyProtections()
        assertEquals(all - installs, dpm.restrictions)

        dpm.installed += "com.duolingo"
        policy.applyProtections()
        assertEquals(all, dpm.restrictions)
        assertEquals(0L, settings.installApprovedUntil)
        assertEquals(null, settings.installApprovedSnapshot)
    }

    @Test
    fun `the periodic check ends an approval once a new app is installed`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        val policy = PolicyManager(dpm, settings, { now })
        settings.openInstallApproval("Duolingo", 60, now, dpm.installed)
        assertFalse(policy.endInstallApprovalIfNewApp())
        assertTrue(settings.isInstallApproved(now))

        dpm.installed += "com.duolingo"
        assertTrue(policy.endInstallApprovalIfNewApp())
        assertFalse(settings.isInstallApproved(now))
    }

    @Test
    fun `an approval with no snapshot ends at the first check`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        settings.installApprovedUntil = now + 60 * 60_000L
        PolicyManager(dpm, settings, { now }).applyProtections()
        assertEquals(all, dpm.restrictions)
        assertEquals(0L, settings.installApprovedUntil)
    }

    @Test
    fun `a clock set back further than the margin ends the approval`() {
        val dpm = FakeGateway(isDeviceOwner = true)
        settings.openInstallApproval("Duolingo", 60, now, dpm.installed)
        var clock = now - 5 * 60_000L // within the 5-minute margin
        val policy = PolicyManager(dpm, settings, { clock })
        policy.applyProtections()
        assertEquals(all - installs, dpm.restrictions)

        clock = now - 5 * 60_000L - 1 // 65 minutes and a bit before the end of a 60-minute window
        policy.applyProtections()
        assertEquals(all, dpm.restrictions)
        assertEquals(0L, settings.installApprovedUntil)
    }
}
