package org.aevora.kids.policy

import android.Manifest
import android.os.UserManager
import org.aevora.kids.store.Settings
import org.aevora.kids.testing.FakeGateway
import org.aevora.kids.testing.MemoryStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PolicyManagerTest {
    private val settings = Settings(MemoryStore())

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
        assertEquals(setOf(Manifest.permission.RECEIVE_SMS), dpm.granted)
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

        policy.startBedtime()
        assertEquals(setOf("com.game"), settings.suspendedPackages)
        assertTrue(settings.bedtime)
    }
}
