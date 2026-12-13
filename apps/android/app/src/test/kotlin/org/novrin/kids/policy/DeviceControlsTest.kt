package org.novrin.kids.policy

import android.os.UserManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.novrin.kids.policy.DeviceControls.AppControl
import org.novrin.kids.policy.DeviceControls.Installs
import org.novrin.kids.store.Settings
import org.novrin.kids.testing.FakeGateway
import org.novrin.kids.testing.MemoryStore
import org.novrin.kids.update.InstallRestriction

class DeviceControlsTest {
    private val now = 1_800_000_000_000L
    private val settings = Settings(MemoryStore()).apply { hotpSecret = ByteArray(20) }
    private val dpm = FakeGateway(isDeviceOwner = true)
    private val policy = PolicyManager(dpm, settings, { now })
    private val installApps = UserManager.DISALLOW_INSTALL_APPS
    private val unknownSources = UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY

    /** As SyncEngine does when the rules arrive. */
    private fun rules(controls: String) {
        settings.cacheRules("rule_set", """[{"child_id":"c","device_controls":$controls}]""")
        DeviceControls.parse(settings.cachedRules("rule_set")).writeFlags(settings)
    }

    @Test
    fun `absent, empty or invalid controls are the defaults`() {
        for (json in listOf(null, "", "not json", "[]", "{}", "[{}]", """[{"device_controls":null}]""", """[{"device_controls":[1]}]""")) {
            assertEquals(DeviceControls(), DeviceControls.parse(json), json)
        }
        val c = DeviceControls.parse(
            """[{"device_controls":{"installs":"everything","usb_file_transfer":"true","camera":0,"safe_browsing":null,
            "apps":{"com.game":"off","com.bad":"paused","1bad.pkg":"off","nodots":"banned","org.novrin.kids":"banned","a.b":"banned"},
            "protected_apps":["com.bank",3,"bad pkg","org.novrin.kids"]}}]""",
        )
        assertEquals(DeviceControls(apps = mapOf("com.game" to AppControl.OFF, "a.b" to AppControl.BANNED), protectedApps = setOf("com.bank")), c)
        val all = DeviceControls.parse("""{"device_controls":{"installs":"all","usb_file_transfer":true,"camera":false,"safe_browsing":true}}""")
        assertEquals(DeviceControls(Installs.ALL, usbFileTransfer = true, camera = false, safeBrowsing = true), all)
    }

    @Test
    fun `installs none blocks both, store only installs from files, all neither`() {
        policy.applyProtections()
        assertTrue(installApps in dpm.restrictions && unknownSources in dpm.restrictions)

        rules("""{"installs":"store"}""")
        policy.applyProtections()
        assertFalse(installApps in dpm.restrictions)
        assertTrue(unknownSources in dpm.restrictions)

        rules("""{"installs":"all"}""")
        policy.applyProtections()
        assertFalse(installApps in dpm.restrictions || unknownSources in dpm.restrictions)
    }

    @Test
    fun `the self-update lifts both install restrictions and puts back the parent's choice`() {
        val restriction = InstallRestriction(dpm, settings, { now }) { false }
        for ((choice, expected) in listOf("none" to setOf(installApps, unknownSources), "store" to setOf(unknownSources), "all" to emptySet())) {
            rules("""{"installs":"$choice"}""")
            policy.applyProtections()
            restriction.lift()
            assertFalse(installApps in dpm.restrictions || unknownSources in dpm.restrictions, choice)
            restriction.restore()
            assertEquals(expected, dpm.restrictions.intersect(setOf(installApps, unknownSources)), choice)
        }
    }

    @Test
    fun `USB file transfer, camera and safe browsing follow the controls`() {
        policy.applyProtections()
        assertTrue(UserManager.DISALLOW_USB_FILE_TRANSFER in dpm.restrictions)
        assertFalse(dpm.cameraOff)
        assertEquals(null, dpm.dnsHost)

        rules("""{"usb_file_transfer":true,"camera":false,"safe_browsing":true}""")
        policy.applyProtections()
        assertFalse(UserManager.DISALLOW_USB_FILE_TRANSFER in dpm.restrictions)
        assertTrue(dpm.cameraOff)
        assertEquals(DeviceControls.SAFE_DNS_HOST, dpm.dnsHost)
        assertTrue(UserManager.DISALLOW_CONFIG_PRIVATE_DNS in dpm.restrictions)

        rules("{}")
        policy.applyProtections()
        assertTrue(UserManager.DISALLOW_USB_FILE_TRANSFER in dpm.restrictions)
        assertFalse(dpm.cameraOff)
        assertEquals(null, dpm.dnsHost)
        assertFalse(UserManager.DISALLOW_CONFIG_PRIVATE_DNS in dpm.restrictions)
    }

    @Test
    fun `a Private DNS host the family chose is left alone`() {
        dpm.dnsHost = "dns.example.org"
        policy.applyProtections()
        assertEquals("dns.example.org", dpm.dnsHost)
    }

    @Test
    fun `an app turned off stays suspended through unlock, and lifting it while locked keeps it suspended`() {
        rules("""{"apps":{"com.game":"off"}}""")
        policy.applyProtections()
        assertEquals(setOf("com.game"), dpm.suspended)

        policy.lock()
        assertEquals(setOf("com.game", "com.video"), dpm.suspended)
        policy.unlock()
        assertEquals(setOf("com.game"), dpm.suspended)

        policy.lock()
        rules("{}")
        policy.applyProtections()
        assertEquals(setOf("com.game", "com.video"), dpm.suspended)
        policy.unlock()
        assertEquals(emptySet<String>(), dpm.suspended)

        rules("""{"apps":{"com.game":"off"}}""")
        policy.applyProtections()
        rules("{}")
        policy.applyProtections()
        assertEquals(emptySet<String>(), dpm.suspended)
    }

    @Test
    fun `a banned app is hidden, also once installed later, and Novrin and the exempt apps are never touched`() {
        dpm.notInstalled = setOf("com.later")
        rules("""{"apps":{"com.video":"banned","com.later":"banned","org.novrin.kids":"banned","com.dialer":"off","com.sms":"banned"},
            "protected_apps":["org.novrin.kids","com.dialer","com.game"]}""")
        policy.applyProtections()
        assertEquals(setOf("com.video"), dpm.hidden)
        assertEquals(setOf("com.game"), dpm.blockedPackages)
        assertEquals(emptySet<String>(), dpm.suspended)
        assertTrue(dpm.touched.none { it in setOf("org.novrin.kids", "com.dialer", "com.sms") }, dpm.touched.toString())
        assertTrue(dpm.uninstallBlockedFlag)

        dpm.notInstalled = emptySet()
        policy.applyProtections() // the PACKAGE_ADDED re-apply
        assertEquals(setOf("com.video", "com.later"), dpm.hidden)

        rules("""{"apps":{"com.later":"banned"}}""")
        policy.applyProtections()
        assertEquals(setOf("com.later"), dpm.hidden)
        assertEquals(emptySet<String>(), dpm.blockedPackages)
    }

    @Test
    fun `only apps Novrin hid or protected are undone`() {
        dpm.hidden += "com.other"
        dpm.blockedPackages += "com.other"
        rules("""{"apps":{"com.video":"banned"},"protected_apps":["com.game"]}""")
        policy.applyProtections()
        rules("{}")
        policy.applyProtections()
        assertEquals(setOf("com.other"), dpm.hidden)
        assertEquals(setOf("com.other"), dpm.blockedPackages)
    }

    @Test
    fun `release undoes camera, safe browsing, hidden, off and protected apps`() {
        rules("""{"camera":false,"safe_browsing":true,"apps":{"com.video":"banned","com.game":"off"},"protected_apps":["com.game"]}""")
        policy.applyProtections()
        assertTrue(dpm.cameraOff && dpm.hidden.isNotEmpty() && dpm.blockedPackages.isNotEmpty() && dpm.suspended.isNotEmpty())

        assertEquals(emptyList<String>(), policy.release())

        assertFalse(dpm.cameraOff)
        assertEquals(null, dpm.dnsHost)
        assertFalse(UserManager.DISALLOW_CONFIG_PRIVATE_DNS in dpm.restrictions)
        assertEquals(emptySet<String>(), dpm.hidden)
        assertEquals(emptySet<String>(), dpm.blockedPackages)
        assertEquals(emptySet<String>(), dpm.suspended)
        assertEquals(emptySet<String>(), settings.controlsHidden + settings.controlsSuspended + settings.controlsUninstallBlocked)
        assertTrue(dpm.deviceOwnerCleared)
    }

    @Test
    fun `release shows and unblocks every hidden or protected app, also ones missing from Novrin's record`() {
        rules("""{"apps":{"com.video":"banned"},"protected_apps":["com.game"]}""")
        policy.applyProtections()
        settings.controlsHidden = emptySet() // the record lost, or an unhide that failed earlier
        settings.controlsUninstallBlocked = emptySet()
        dpm.hidden += "com.lost"
        dpm.blockedPackages += "com.lost"

        policy.release()

        assertEquals(emptySet<String>(), dpm.hidden)
        assertEquals(emptySet<String>(), dpm.blockedPackages)
        assertTrue(dpm.deviceOwnerCleared)
        val lastUndo = maxOf(dpm.log.lastIndexOf("setApplicationHidden"), dpm.log.lastIndexOf("setPackageUninstallBlocked"))
        assertTrue(lastUndo < dpm.log.indexOf("clearDeviceOwner"), dpm.log.toString())
    }

    @Test
    fun `a throwing Private DNS call skips no other control, and restore clears its record even when re-applying throws`() {
        dpm.failing += "setPrivateDnsHost"
        rules("""{"safe_browsing":true,"camera":false,"apps":{"com.game":"off","com.video":"banned"},"protected_apps":["com.game"]}""")
        assertTrue(policy.applyProtections())
        assertTrue(dpm.cameraOff)
        assertEquals(setOf("com.game"), dpm.suspended)
        assertEquals(setOf("com.video"), dpm.hidden)
        assertEquals(setOf("com.game"), dpm.blockedPackages)

        val restriction = InstallRestriction(dpm, settings, { now }) { false }
        restriction.lift()
        dpm.failing += "setUninstallBlocked"
        org.junit.jupiter.api.assertThrows<SecurityException> { restriction.restore() }
        assertEquals(0L, settings.installRestrictionLiftedAt)
    }

    @Test
    fun `the never-touch rule refuses Novrin, exempt and role apps, named essentials and system apps with no launcher`() {
        val facts = NeverTouchFacts(
            systemApps = setOf("com.oem.service", "com.oem.gallery", "com.android.phone"),
            launchable = setOf("com.oem.gallery", "com.game"),
            roleHolders = setOf("com.oem.home", "com.oem.settings"),
        )
        val rule = NeverTouch("org.novrin.kids", setOf("com.dialer"), facts)
        for (pkg in listOf(
            "org.novrin.kids", "com.dialer", "com.oem.home", "com.oem.settings", "com.android.systemui", "com.android.settings",
            "com.google.android.packageinstaller", "com.android.permissioncontroller", "com.google.android.gms",
            "com.google.android.gsf", "com.android.vending", "com.android.providers.telephony", "com.android.phone",
            "com.google.android.networkstack", "com.android.ims", "com.oem.service",
        )) assertFalse(rule.allows(pkg), pkg)
        for (pkg in listOf("com.game", "com.oem.gallery", "com.not.installed")) assertTrue(rule.allows(pkg), pkg)
    }

    @Test
    fun `controls on the home app, Play Store, GMS or a system app with no launcher are ignored`() {
        dpm.systemApps = setOf("com.oem.service")
        dpm.roleHolders = setOf("com.oem.home")
        rules("""{"apps":{"com.oem.service":"banned","com.oem.home":"off","com.android.vending":"banned","com.video":"banned"},
            "protected_apps":["com.google.android.gms","com.oem.service"]}""")
        policy.applyProtections()
        assertEquals(setOf("com.video"), dpm.hidden)
        assertEquals(emptySet<String>(), dpm.suspended)
        assertEquals(emptySet<String>(), dpm.blockedPackages)
    }
}
