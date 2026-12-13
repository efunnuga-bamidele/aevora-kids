package org.aevora.kids.policy

import org.aevora.kids.store.Settings
import org.aevora.kids.testing.FakeGateway
import org.aevora.kids.testing.MemoryStore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExemptPackagesTest {
    private class FakeSource(
        var dialer: String? = "com.dialer",
        var sms: String? = "com.sms",
        var alarms: Set<String> = setOf("com.oem.clock"),
        var contacts: Set<String> = setOf("com.oem.contacts"),
    ) : PackageSource {
        override val self = "org.aevora.kids"

        override fun defaultDialer() = dialer

        override fun defaultSms() = sms

        override fun alarmApps() = alarms

        override fun contactsApps() = contacts
    }

    @Test
    fun `this app, calls, SMS, the alarm clock and contacts are exempt`() {
        val exempt = ExemptPackages.build(FakeSource())

        for (p in listOf("org.aevora.kids", "com.dialer", "com.sms", "com.oem.clock", "com.oem.contacts")) {
            assertTrue(p in exempt, p)
        }
        assertFalse("com.game" in exempt)
    }

    @Test
    fun `every alarm and contacts handler is exempt, not only the first`() {
        val exempt = ExemptPackages.build(FakeSource(alarms = setOf("com.a.clock", "com.b.clock"), contacts = setOf("com.c", "com.d")))

        assertTrue(exempt.containsAll(setOf("com.a.clock", "com.b.clock", "com.c", "com.d")))
    }

    @Test
    fun `the OEM allowlist is exempt even when no handler is found`() {
        val exempt = ExemptPackages.build(FakeSource(dialer = null, sms = null, alarms = emptySet(), contacts = emptySet()))

        assertEquals(setOf("org.aevora.kids") + ExemptPackages.OEM_ALLOWLIST, exempt)
        assertTrue("com.android.deskclock" in exempt)
        assertTrue("com.transsion.deskclock" in exempt)
    }

    @Test
    fun `LOCK leaves the exempt apps running`() {
        val dpm = FakeGateway(isDeviceOwner = true).apply {
            launchable = setOf("org.aevora.kids", "com.dialer", "com.sms", "com.android.deskclock", "com.game")
            exempt = ExemptPackages.build(FakeSource())
        }
        PolicyManager(dpm, Settings(MemoryStore())).lock()

        assertEquals(setOf("com.game"), dpm.suspended)
    }
}
