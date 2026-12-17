package org.novrin.kids.policy

import android.os.UserManager

/**
 * User restrictions applied while the app is Device Owner (PLAN.md 7.4, 7.8, 7.9). Each one is on by
 * default and has a flag in [org.novrin.kids.store.Settings] so a parent can relax it.
 * The UserManager names are compile-time constants, so this enum loads in plain JVM tests.
 */
enum class Protection(val restriction: String, val label: String) {
    FACTORY_RESET(UserManager.DISALLOW_FACTORY_RESET, "Factory reset blocked"),
    SAFE_BOOT(UserManager.DISALLOW_SAFE_BOOT, "Safe mode blocked"),
    ADD_USER(UserManager.DISALLOW_ADD_USER, "Adding users blocked"),
    MODIFY_ACCOUNTS(UserManager.DISALLOW_MODIFY_ACCOUNTS, "Account changes blocked"),
    DEBUGGING(UserManager.DISALLOW_DEBUGGING_FEATURES, "Developer options blocked"),
    USB_FILE_TRANSFER(UserManager.DISALLOW_USB_FILE_TRANSFER, "USB file transfer blocked"),
    CONFIG_DATE_TIME(UserManager.DISALLOW_CONFIG_DATE_TIME, "Date and time locked"),
    CONFIG_MOBILE_NETWORKS(UserManager.DISALLOW_CONFIG_MOBILE_NETWORKS, "Mobile network settings locked"),
    CONFIG_TETHERING(UserManager.DISALLOW_CONFIG_TETHERING, "Hotspot blocked"),
    /**
     * A parent's `approve_install` lifts this for a time-boxed window (Settings.installApprovedUntil, PolicyManager).
     * App updates and Device Owner installs are blocked too while it is on.
     */
    INSTALL_APPS(UserManager.DISALLOW_INSTALL_APPS, "App installs blocked"),
    /** Installs from APK files (any source but the Play Store); set by the parent's `installs` control. API 29. */
    INSTALL_UNKNOWN_SOURCES(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY, "Installs from files blocked"),
    /** Airplane mode would cut the phone off from SMS commands. API 28+, below minSdk 29. */
    AIRPLANE_MODE(UserManager.DISALLOW_AIRPLANE_MODE, "Airplane mode blocked"),
    /** Force stop, clear data and disable in Settings. On API 30+ the flag also covers setUserControlDisabledPackages for this app. */
    APPS_CONTROL(UserManager.DISALLOW_APPS_CONTROL, "Force stop and clear data blocked"),
    ;

    companion object {
        /** Treated as off while [org.novrin.kids.store.Settings.isSetupMode]: USB setup (adb) and signing accounts in. */
        val LIFTED_IN_SETUP_MODE = setOf(DEBUGGING, MODIFY_ACCOUNTS)
    }
}
