package org.novrin.parent.domain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.novrin.parent.domain.ScheduleRules.Checked

/**
 * Ported from the website's lib/device-controls.ts (parseDeviceControls, parseControlForm, patchFor, appRows, isShown).
 * Keep the two in step. Phone controls per child live in rule_set.device_controls; an absent or unreadable key is its
 * default, and a save changes only the keys its change sets, keeping every other stored key.
 */
object DeviceControls {
    val INSTALLS = listOf("none", "store", "all")
    val APP_STATES = listOf("on", "off", "banned")
    val FLAGS = listOf("usb_file_transfer", "camera", "safe_browsing")
    const val MAX_APP_ENTRIES = 500

    data class Controls(
        val installs: String = "none",
        val usbFileTransfer: Boolean = false,
        val camera: Boolean = true,
        val safeBrowsing: Boolean = false,
        val apps: Map<String, String> = emptyMap(),
        val protectedApps: List<String> = emptyList(),
    ) {
        fun flag(control: String) = when (control) {
            "usb_file_transfer" -> usbFileTransfer
            "camera" -> camera
            else -> safeBrowsing
        }
    }

    const val NOVRIN_ERROR = "Novrin Kids always stays on. It can't be paused, banned or protected here."
    const val PACKAGE_ERROR = "Enter the app's package name, e.g. com.zhiliaoapp.musically (letters, digits and dots)."
    const val SYSTEM_ERROR = "This is part of Android itself. Turning it off could stop calls or internet, so it can't be changed here."
    const val TOO_MANY = "You can list up to $MAX_APP_ENTRIES apps. Turn some back on first."

    private fun usable(p: String) = ScheduleRules.isPackageName(p) && p != ScheduleRules.NOVRIN_PACKAGE

    /** Tolerant read of rule_set.device_controls: unknown or invalid values fall back to their defaults. */
    fun parse(json: JsonElement?): Controls {
        val o = json as? JsonObject ?: return Controls()
        val apps = linkedMapOf<String, String>()
        for ((p, s) in o["apps"] as? JsonObject ?: emptyMap()) {
            if (apps.size >= MAX_APP_ENTRIES) break
            val state = (s as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (usable(p) && (state == "off" || state == "banned")) apps[p] = state
        }
        val protectedApps = (o["protected_apps"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf(::usable) }
            ?.distinct()?.take(MAX_APP_ENTRIES).orEmpty()
        fun bool(k: String, default: Boolean) = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: default
        val installs = (o["installs"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return Controls(
            installs = installs?.takeIf { it in INSTALLS } ?: "none",
            usbFileTransfer = bool("usb_file_transfer", false),
            camera = bool("camera", true),
            safeBrowsing = bool("safe_browsing", false),
            apps = apps,
            protectedApps = protectedApps,
        )
    }

    /** One change a parent makes on the Phone controls screen. */
    sealed interface Change {
        data class Installs(val value: String) : Change
        data class Flag(val control: String, val value: Boolean) : Change
        data class App(val pkg: String, val state: String, val protect: Boolean) : Change
        data class Ban(val pkg: String) : Change
    }

    private fun checkPackage(pkg: String): Checked<String> {
        val p = pkg.trim()
        if (p == ScheduleRules.NOVRIN_PACKAGE) return Checked.Errors(mapOf("package" to NOVRIN_ERROR))
        if (!ScheduleRules.isPackageName(p)) return Checked.Errors(mapOf("package" to PACKAGE_ERROR))
        return Checked.Ok(p)
    }

    fun checkInstalls(value: String): Checked<Change> =
        if (value in INSTALLS) Checked.Ok(Change.Installs(value)) else Checked.Errors(mapOf("value" to "Choose how new apps may be installed."))

    fun checkFlag(control: String, value: Boolean): Checked<Change> =
        if (control in FLAGS) Checked.Ok(Change.Flag(control, value)) else Checked.Errors(mapOf("form" to "Unknown setting."))

    /** An app's state (on, off, banned) and whether it can't be uninstalled; parts of Android may only be On. */
    fun checkApp(pkg: String, state: String, protect: Boolean): Checked<Change> {
        val p = when (val c = checkPackage(pkg)) {
            is Checked.Errors -> return c
            is Checked.Ok -> c.value
        }
        if (state !in APP_STATES) return Checked.Errors(mapOf("state" to "Choose On, Off or Banned."))
        if (state != "on" && ScheduleRules.isProtectedSystemPackage(p)) return Checked.Errors(mapOf("package" to SYSTEM_ERROR))
        return Checked.Ok(Change.App(p, state, protect))
    }

    /** Bans an app by package name, typically one that isn't installed; never a part of Android. */
    fun checkBan(pkg: String): Checked<Change> {
        val p = when (val c = checkPackage(pkg)) {
            is Checked.Errors -> return c
            is Checked.Ok -> c.value
        }
        if (ScheduleRules.isProtectedSystemPackage(p)) return Checked.Errors(mapOf("package" to SYSTEM_ERROR))
        return Checked.Ok(Change.Ban(p))
    }

    /** The next device_controls value: [stored] with the keys [change] sets replaced (computed from the parsed controls). */
    fun patch(stored: JsonElement?, change: Change): Checked<JsonObject> {
        val raw = LinkedHashMap(stored as? JsonObject ?: emptyMap())
        val current = parse(stored)
        fun apps(pkg: String, state: String): Map<String, String>? {
            val apps = LinkedHashMap(current.apps)
            apps.remove(pkg)
            if (state != "on") {
                if (apps.size >= MAX_APP_ENTRIES) return null
                apps[pkg] = state
            }
            return apps
        }
        fun appsJson(m: Map<String, String>) = JsonObject(m.mapValues { JsonPrimitive(it.value) })
        when (change) {
            is Change.Installs -> raw["installs"] = JsonPrimitive(change.value)
            is Change.Flag -> raw[change.control] = JsonPrimitive(change.value)
            is Change.Ban -> raw["apps"] = appsJson(apps(change.pkg, "banned") ?: return Checked.Errors(mapOf("form" to TOO_MANY)))
            is Change.App -> {
                val next = apps(change.pkg, change.state) ?: return Checked.Errors(mapOf("form" to TOO_MANY))
                val others = current.protectedApps.filter { it != change.pkg }
                if (change.protect && others.size >= MAX_APP_ENTRIES) return Checked.Errors(mapOf("form" to TOO_MANY))
                raw["apps"] = appsJson(next)
                raw["protected_apps"] = JsonArray((if (change.protect) others + change.pkg else others).map(::JsonPrimitive))
            }
        }
        return Checked.Ok(JsonObject(raw))
    }

    /** One app on the screen: reported apps from all of a child's devices, plus listed apps not installed anywhere. */
    data class AppRow(val pkg: String, val label: String, val system: Boolean, val installed: Boolean, val state: String, val protect: Boolean) {
        val name get() = label.ifEmpty { pkg }

        /**
         * The row for [org.novrin.parent.ui.AppPicker]: its category is "fun" (the picker's untouched marker) unless the
         * parent has changed the app, so the picker shows changed system apps as isShown does here.
         */
        fun pickerRow() = ScheduleRules.AppRow(pkg, label, system, installed, if (state != "on" || protect) state else "fun")
    }

    /** device_app rows merged by package (as ScheduleRules.appRows), plus any app in the controls no device reports. Sorted by name. */
    fun appRows(reported: List<ScheduleRules.Reported>, controls: Controls): List<AppRow> {
        val byPkg = linkedMapOf<String, AppRow>()
        fun row(pkg: String, label: String, system: Boolean, installed: Boolean) =
            AppRow(pkg, label, system, installed, controls.apps[pkg] ?: "on", pkg in controls.protectedApps)
        for (r in reported) {
            if (r.pkg == ScheduleRules.NOVRIN_PACKAGE) continue
            val seen = byPkg[r.pkg]
            byPkg[r.pkg] = if (seen == null) row(r.pkg, r.label.trim(), r.system, true)
            else seen.copy(label = seen.label.ifEmpty { r.label.trim() }, system = seen.system && r.system)
        }
        for (p in controls.apps.keys + controls.protectedApps) if (p !in byPkg) byPkg[p] = row(p, "", false, false)
        return byPkg.values.sortedBy { it.name.lowercase() }
    }
}
