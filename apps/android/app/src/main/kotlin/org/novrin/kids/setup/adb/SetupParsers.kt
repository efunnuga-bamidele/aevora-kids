package org.novrin.kids.setup.adb

/** The only shell commands the setup may run. [SetupShell.run] refuses everything else. */
object SetupCommands {
    const val DUMPSYS_ACCOUNT = "dumpsys account"
    const val LIST_USERS = "pm list users"
    const val LIST_OWNERS = "dpm list-owners"
    const val SET_DEVICE_OWNER = "dpm set-device-owner org.novrin.kids/.admin.NovrinAdminReceiver"
    const val GET_ADB_WIFI = "settings get global adb_wifi_enabled"
    const val DISABLE_ADB_WIFI = "settings put global adb_wifi_enabled 0"
    /** Usage access for fun time (SHARED_RULES.md 4): Device Owner does not get it, and nothing else can grant it. */
    const val ALLOW_USAGE_ACCESS = "appops set org.novrin.kids GET_USAGE_STATS allow"

    val ALLOWED: Set<String> =
        setOf(DUMPSYS_ACCOUNT, LIST_USERS, LIST_OWNERS, SET_DEVICE_OWNER, GET_ADB_WIFI, DISABLE_ADB_WIFI, ALLOW_USAGE_ACCESS)
}

data class AccountEntry(val type: String, val name: String) {
    // Account names are personal (email addresses): keep them out of logs and crash reports.
    override fun toString() = "AccountEntry(type=$type)"
}

sealed interface DeviceOwnerResult {
    data object Ok : DeviceOwnerResult
    /** Some account (Google, Mi, Samsung...) is still signed in on the phone. */
    data object AccountsPresent : DeviceOwnerResult
    /** More than one user or profile exists (guest, Second space, work profile...). */
    data object UsersPresent : DeviceOwnerResult
    data object OwnerAlreadySet : DeviceOwnerResult
    /** Xiaomi/HyperOS: Developer options > "USB debugging (Security settings)" must be turned on. */
    data object XiaomiSecuritySettingNeeded : DeviceOwnerResult
    data class Failed(val message: String) : DeviceOwnerResult
}

object SetupParsers {
    // `Account {name=x@gmail.com, type=com.google}` on its own line (AOSP 10-16, Samsung, Xiaomi/HyperOS).
    // The type never contains a comma, so the name is everything before the last ", type=".
    private val ACCOUNT_LINE = Regex("""^\s*Account\s*\{name=(.*), type=([^,{}]+)\}\s*$""")
    private val USER_LINE = Regex("""UserInfo\{(\d+):""")
    private val OWNER_ADMIN = Regex("""admin=([^,\s}]+)""")

    /** The (type, name) of every account in `dumpsys account`, across users, without duplicates. */
    fun accounts(dumpsys: String): List<AccountEntry> = dumpsys.lineSequence()
        .mapNotNull { ACCOUNT_LINE.find(it) }
        .map { AccountEntry(type = it.groupValues[2].trim(), name = it.groupValues[1].trim()) }
        .distinct()
        .toList()

    /** Distinct users listed by `pm list users`. */
    fun userCount(pmListUsers: String): Int =
        USER_LINE.findAll(pmListUsers).map { it.groupValues[1] }.distinct().count()

    /** The Device Owner admin component from `dpm list-owners`, or null. */
    fun deviceOwner(listOwners: String): String? = listOwners.lineSequence()
        .firstOrNull { it.contains("DeviceOwner") }
        ?.let { OWNER_ADMIN.find(it)?.groupValues?.get(1) }

    /** Classifies the output of `dpm set-device-owner` (stdout and stderr together). */
    fun deviceOwnerResult(output: String, exitCode: Int): DeviceOwnerResult {
        val text = output.lowercase()
        return when {
            text.contains("success: device owner set") -> DeviceOwnerResult.Ok
            text.contains("manage_device_admins") -> DeviceOwnerResult.XiaomiSecuritySettingNeeded
            text.contains("already some accounts") || text.contains("already several accounts") ||
                text.contains("accounts on the device") -> DeviceOwnerResult.AccountsPresent
            text.contains("already several users") || text.contains("users on the device") ->
                DeviceOwnerResult.UsersPresent
            text.contains("device owner") && (text.contains("is already set") || text.contains("already has")) ->
                DeviceOwnerResult.OwnerAlreadySet
            exitCode == 0 && text.contains("success") -> DeviceOwnerResult.Ok
            else -> DeviceOwnerResult.Failed(firstMeaningfulLine(output) ?: "dpm exited with $exitCode")
        }
    }

    private fun firstMeaningfulLine(output: String): String? = output.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() && !it.startsWith("at ") }
        ?.take(200)
}
