package org.novrin.kids.policy

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import android.os.UserManager
import org.novrin.kids.store.Settings
import org.novrin.kids.store.StoreUnreadableException
import org.novrin.kids.sync.Clock

/**
 * The app and device controls a parent sets for the child (`rule_set.device_controls`, migration
 * 20261213180000_device_controls.sql). An absent or invalid field is its default; package names that are not valid,
 * and this app itself, are dropped.
 */
data class DeviceControls(
    val installs: Installs = Installs.NONE,
    val usbFileTransfer: Boolean = false,
    val camera: Boolean = true,
    val safeBrowsing: Boolean = false,
    val apps: Map<String, AppControl> = emptyMap(),
    val protectedApps: Set<String> = emptySet(),
) {
    enum class Installs(val wire: String) { NONE("none"), STORE("store"), ALL("all") }

    /** `off` = suspended (paused), `banned` = hidden, also when installed later. */
    enum class AppControl(val wire: String) { OFF("off"), BANNED("banned") }

    /**
     * Sets the per-protection flags these controls decide, so [PolicyManager.applyProtections] applies them: installs
     * ([Protection.INSTALL_APPS], [Protection.INSTALL_UNKNOWN_SOURCES]) and USB file transfer. Called when the rules
     * arrive, so a later re-apply (an update's restore included) keeps them.
     */
    fun writeFlags(settings: Settings) {
        settings.setEnabled(Protection.INSTALL_APPS, installs == Installs.NONE)
        settings.setEnabled(Protection.INSTALL_UNKNOWN_SOURCES, installs != Installs.ALL)
        settings.setEnabled(Protection.USB_FILE_TRANSFER, !usbFileTransfer)
    }

    companion object {
        const val SELF = "org.novrin.kids"
        /** Family filter of CleanBrowsing, set as Private DNS when safe browsing is on. */
        const val SAFE_DNS_HOST = "family-filter-dns.cleanbrowsing.org"
        private val PACKAGE = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

        fun isPackageName(s: String): Boolean = s.length <= 255 && PACKAGE.matches(s)

        /** [json] is the cached `rule_set` response: an array with the child's row (or that row alone). */
        fun parse(json: String?): DeviceControls {
            val c = controlsObject(json) ?: return DeviceControls()
            return DeviceControls(
                installs = Installs.entries.firstOrNull { it.wire == c.string("installs") } ?: Installs.NONE,
                usbFileTransfer = c.bool("usb_file_transfer") ?: false,
                camera = c.bool("camera") ?: true,
                safeBrowsing = c.bool("safe_browsing") ?: false,
                apps = (c["apps"] as? JsonObject).orEmpty().mapNotNull { (pkg, v) ->
                    val control = AppControl.entries.firstOrNull { it.wire == (v as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                    if (control != null && usable(pkg)) pkg to control else null
                }.toMap(),
                protectedApps = (c["protected_apps"] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.filter(::usable).toSet(),
            )
        }

        /**
         * SHA-256 of the `device_controls` object as the server sent it (empty object when absent): changes when the
         * parent saves different controls, so a suspended safe browsing ([Settings.safeBrowsingSuspendedDigest]) resumes.
         */
        fun digest(json: String?): String {
            val bytes = (controlsObject(json) ?: JsonObject(emptyMap())).toString().toByteArray()
            return java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }

        private fun controlsObject(json: String?): JsonObject? {
            val row = try {
                when (val e = json?.let(Json::parseToJsonElement)) {
                    is JsonArray -> e.firstOrNull() as? JsonObject
                    is JsonObject -> e
                    else -> null
                }
            } catch (e: IllegalArgumentException) { // kotlinx SerializationException is one
                null
            }
            return row?.get("device_controls") as? JsonObject
        }

        private fun usable(pkg: String) = pkg != SELF && isPackageName(pkg)

        private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.bool(key: String): Boolean? = (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

        private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()

        private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
    }
}

/**
 * Applies the controls other than the restriction flags: camera, safe browsing, apps turned off or banned, protected
 * apps. Never acts on a package [NeverTouch] refuses. Packages it suspends, hides or blocks
 * from uninstall are recorded in [Settings], so it only ever undoes its own. The caller checks Device Owner.
 */
class DeviceControlsApplier(
    private val dpm: DevicePolicyGateway,
    private val settings: Settings,
    /** Runs the Private DNS step, which blocks (@WorkerThread); [PolicyManager] moves it off the main thread. */
    private val runPrivateDns: (() -> Unit) -> Unit = { it() },
    private val clock: Clock = Clock(System::currentTimeMillis),
    private val log: (String) -> Unit = PolicyLog::info,
) {

    /** Each control is its own step: one that throws never skips the others. Returns the failures, for the log. */
    fun apply(controls: DeviceControls): List<String> {
        val failed = mutableListOf<String>()
        fun step(name: String, block: () -> Unit) {
            try { block() } catch (e: RuntimeException) { failed += "$name: $e" }
        }
        step("camera") { dpm.setCameraDisabled(!controls.camera) }
        step("private DNS") { runPrivateDns { applyPrivateDns(controls) } }

        val never = NeverTouch(DeviceControls.SELF, dpm.alwaysAllowedPackages(), dpm.neverTouchFacts())
        fun wanted(c: DeviceControls.AppControl) = controls.apps.filterValues { it == c }.keys.filter(never::allows).toSet()

        // Off: suspended on every apply, so an app installed later is caught too. Not installed: not recorded.
        step("apps off") {
            val off = wanted(DeviceControls.AppControl.OFF)
            val wasOff = settings.controlsSuspended
            val notSuspended = dpm.setPackagesSuspended(off, true)
            val lifted = wasOff - off
            if (settings.locked) {
                // The phone is locked: they stay suspended, now held by the lock, so UNLOCK releases them.
                settings.suspendedPackages = settings.suspendedPackages + lifted
                settings.controlsSuspended = off - notSuspended
            } else {
                // One the schedule blocks stays suspended, now held by the schedule alone.
                val stuck = dpm.setPackagesSuspended(lifted - settings.scheduleSuspended, false)
                settings.controlsSuspended = (off - notSuspended) + stuck
            }
        }

        step("apps banned") {
            val banned = wanted(DeviceControls.AppControl.BANNED)
            val hidden = banned.filter { dpm.setApplicationHidden(it, true) }.toSet()
            val stillHidden = (settings.controlsHidden - banned).filterNot { dpm.setApplicationHidden(it, false) }.toSet()
            settings.controlsHidden = hidden + stillHidden
        }

        step("protected apps") {
            val protect = controls.protectedApps.filter(never::allows).toSet()
            for (pkg in protect) dpm.setPackageUninstallBlocked(pkg, true)
            for (pkg in settings.controlsUninstallBlocked - protect) dpm.setPackageUninstallBlocked(pkg, false)
            settings.controlsUninstallBlocked = protect
        }
        return failed
    }

    /** Blocks for seconds (the host may be checked): never call it on the main thread. */
    fun applyPrivateDns(controls: DeviceControls) {
        val dnsHost = dpm.privateDnsHost()
        if (controls.safeBrowsing && !safeBrowsingSuspended()) {
            val result = if (dnsHost == DeviceControls.SAFE_DNS_HOST) PRIVATE_DNS_SET_NO_ERROR else dpm.setPrivateDnsHost(DeviceControls.SAFE_DNS_HOST)
            if (result == PRIVATE_DNS_SET_NO_ERROR) {
                dpm.addUserRestriction(PRIVATE_DNS_RESTRICTION)
                settings.safeBrowsingActive = true
            } else {
                // Not in force: the setting is left unlocked so DNS can never be stuck on a host that does not answer.
                dpm.clearUserRestriction(PRIVATE_DNS_RESTRICTION)
                settings.safeBrowsingActive = false
                log("safe browsing not active: setting Private DNS returned $result")
            }
        } else {
            // Only a host Novrin set is taken back; a mode the family chose themselves stays.
            if (dnsHost == DeviceControls.SAFE_DNS_HOST) dpm.setPrivateDnsHost(null)
            dpm.clearUserRestriction(PRIVATE_DNS_RESTRICTION)
            settings.safeBrowsingActive = false
        }
    }

    /**
     * Safe browsing was suspended for an unreachable Private DNS ([SafeBrowsingWatch]) and neither the day nor the
     * parent's controls have changed since. A suspension that has ended is forgotten here.
     */
    private fun safeBrowsingSuspended(): Boolean {
        val until = settings.safeBrowsingSuspendedUntil
        if (until == 0L) return false
        val now = clock.nowMillis()
        // An end further than the suspension ahead means the clock was set back: it has ended.
        val inTime = now < until && until - now <= SafeBrowsingWatch.SUSPEND_MS
        if (inTime && settings.safeBrowsingSuspendedDigest == DeviceControls.digest(settings.cachedRules("rule_set"))) return true
        settings.safeBrowsingSuspendedUntil = 0L
        settings.safeBrowsingSuspendedDigest = null
        log("safe browsing resumed: " + if (inTime) "the parent changed the controls" else "the suspension ended")
        return false
    }

    /**
     * Undoes everything [apply] did (the release): camera on, Novrin's Private DNS host taken back, hidden apps shown,
     * uninstall allowed again. Not only the recorded ones: every installed app that is hidden or blocked from uninstall
     * is undone too, as only this Device Owner does that and nothing can undo it once Device Owner is given up (an
     * unreadable record must not leave an app hidden for good). Suspended apps are released by [PolicyManager.release] itself, the restriction cleared
     * with the others there. Each step runs even if another throws; returns the failures.
     */
    fun undo(): List<String> {
        val failed = mutableListOf<String>()
        fun step(name: String, block: () -> Unit) {
            try { block() } catch (e: RuntimeException) { failed += "$name: $e" }
        }
        step("camera") { dpm.setCameraDisabled(false) }
        step("private DNS") { if (dpm.privateDnsHost() == DeviceControls.SAFE_DNS_HOST) dpm.setPrivateDnsHost(null) }
        step("show apps") {
            val recorded = try { settings.controlsHidden } catch (e: StoreUnreadableException) { emptySet() }
            val stuck = (recorded + dpm.hiddenPackages()).filterNot { dpm.setApplicationHidden(it, false) }
            if (stuck.isNotEmpty()) failed += "show apps: still hidden $stuck"
            settings.controlsHidden = emptySet()
        }
        step("allow uninstall of apps") {
            val recorded = try { settings.controlsUninstallBlocked } catch (e: StoreUnreadableException) { emptySet() }
            for (pkg in recorded + dpm.uninstallBlockedPackages()) {
                step("allow uninstall of $pkg") { dpm.setPackageUninstallBlocked(pkg, false) }
            }
            settings.controlsUninstallBlocked = emptySet()
        }
        return failed
    }

    companion object {
        const val PRIVATE_DNS_RESTRICTION = UserManager.DISALLOW_CONFIG_PRIVATE_DNS
        /** DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR. */
        const val PRIVATE_DNS_SET_NO_ERROR = 0
    }
}

/** android.util.Log, silent in JVM tests (where its methods are stubs that throw). Never given secrets. */
internal object PolicyLog {
    fun info(message: String) {
        try { android.util.Log.i("NovrinPolicy", message) } catch (e: RuntimeException) { /* JVM tests */ }
    }
}

/** What the phone reports for [NeverTouch]; hidden apps included, so an app Novrin hid is judged as when shown. */
data class NeverTouchFacts(
    /** FLAG_SYSTEM or FLAG_UPDATED_SYSTEM_APP. */
    val systemApps: Set<String>,
    /** Packages with a launcher activity. */
    val launchable: Set<String>,
    /** The default home app, Settings, the package installer and the permission controller as resolved on the phone. */
    val roleHolders: Set<String>,
)

/**
 * The one rule for which packages the parent's app controls (off, banned, protected) may act on. Turning off or hiding
 * any of these could leave the phone unable to sync, call, update or be released, with no factory reset to recover.
 */
class NeverTouch(private val self: String, private val alwaysAllowed: Set<String>, private val facts: NeverTouchFacts) {
    fun allows(pkg: String): Boolean =
        pkg != self && pkg !in alwaysAllowed && pkg !in facts.roleHolders && pkg !in NAMED &&
            !(pkg in facts.systemApps && pkg !in facts.launchable)

    companion object {
        /** Named in case the phone's lookups miss them: system UI, Settings, installer, permissions, Play, telephony, network. */
        val NAMED: Set<String> = org.novrin.kids.data.DataCandidates.SYSTEM_ESSENTIALS + setOf(
            "com.android.systemui",
            "com.android.settings",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
            "com.android.shell",
            "com.android.providers.settings",
            "com.android.server.telecom",
            "com.android.carrierconfig",
            "com.android.ons",
        )
    }
}
