package org.novrin.kids.policy

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import android.os.UserManager
import org.novrin.kids.store.Settings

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
            val row = try {
                when (val e = json?.let(Json::parseToJsonElement)) {
                    is JsonArray -> e.firstOrNull() as? JsonObject
                    is JsonObject -> e
                    else -> null
                }
            } catch (e: IllegalArgumentException) { // kotlinx SerializationException is one
                null
            }
            val c = row?.get("device_controls") as? JsonObject ?: return DeviceControls()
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

        private fun usable(pkg: String) = pkg != SELF && isPackageName(pkg)

        private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.bool(key: String): Boolean? = (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

        private fun JsonObject?.orEmpty(): Map<String, JsonElement> = this ?: emptyMap()

        private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()
    }
}

/**
 * Applies the controls other than the restriction flags: camera, safe browsing, apps turned off or banned, protected
 * apps. Never acts on this app or on [DevicePolicyGateway.alwaysAllowedPackages]. Packages it suspends, hides or blocks
 * from uninstall are recorded in [Settings], so it only ever undoes its own. The caller checks Device Owner.
 */
class DeviceControlsApplier(private val dpm: DevicePolicyGateway, private val settings: Settings) {

    fun apply(controls: DeviceControls) {
        dpm.setCameraDisabled(!controls.camera)
        val dnsHost = dpm.privateDnsHost()
        if (controls.safeBrowsing) {
            if (dnsHost != DeviceControls.SAFE_DNS_HOST) dpm.setPrivateDnsHost(DeviceControls.SAFE_DNS_HOST)
            dpm.addUserRestriction(PRIVATE_DNS_RESTRICTION)
        } else {
            // Only a host Novrin set is taken back; a mode the family chose themselves stays.
            if (dnsHost == DeviceControls.SAFE_DNS_HOST) dpm.setPrivateDnsHost(null)
            dpm.clearUserRestriction(PRIVATE_DNS_RESTRICTION)
        }

        val never = dpm.alwaysAllowedPackages() + DeviceControls.SELF
        fun wanted(c: DeviceControls.AppControl) = controls.apps.filterValues { it == c }.keys - never

        // Off: suspended on every apply, so an app installed later is caught too. Not installed: not recorded.
        val off = wanted(DeviceControls.AppControl.OFF)
        val wasOff = settings.controlsSuspended
        val notSuspended = dpm.setPackagesSuspended(off, true)
        val lifted = wasOff - off
        if (settings.locked || settings.bedtime) {
            // The phone is locked: they stay suspended, now held by the lock, so UNLOCK releases them.
            settings.suspendedPackages = settings.suspendedPackages + lifted
            settings.controlsSuspended = off - notSuspended
        } else {
            val stuck = dpm.setPackagesSuspended(lifted, false)
            settings.controlsSuspended = (off - notSuspended) + stuck
        }

        val banned = wanted(DeviceControls.AppControl.BANNED)
        val hidden = banned.filter { dpm.setApplicationHidden(it, true) }.toSet()
        val stillHidden = (settings.controlsHidden - banned).filterNot { dpm.setApplicationHidden(it, false) }.toSet()
        settings.controlsHidden = hidden + stillHidden

        val protect = controls.protectedApps - never
        for (pkg in protect) dpm.setPackageUninstallBlocked(pkg, true)
        for (pkg in settings.controlsUninstallBlocked - protect) dpm.setPackageUninstallBlocked(pkg, false)
        settings.controlsUninstallBlocked = protect
    }

    /**
     * Undoes everything [apply] did (the release): camera on, Novrin's Private DNS host taken back, hidden apps shown,
     * uninstall allowed again. Suspended apps are released by [PolicyManager.release] itself, the restriction cleared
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
            val stuck = settings.controlsHidden.filterNot { dpm.setApplicationHidden(it, false) }
            if (stuck.isNotEmpty()) failed += "show apps: still hidden $stuck"
            settings.controlsHidden = emptySet()
        }
        step("allow uninstall of apps") {
            for (pkg in settings.controlsUninstallBlocked) dpm.setPackageUninstallBlocked(pkg, false)
            settings.controlsUninstallBlocked = emptySet()
        }
        return failed
    }

    companion object {
        const val PRIVATE_DNS_RESTRICTION = UserManager.DISALLOW_CONFIG_PRIVATE_DNS
    }
}
