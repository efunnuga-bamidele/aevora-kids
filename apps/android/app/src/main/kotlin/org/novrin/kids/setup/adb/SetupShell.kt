package org.novrin.kids.setup.adb

/**
 * Talks to this phone's own adbd over Wireless debugging (Android 11+) so Novrin Kids can make itself
 * Device Owner without a computer: pair once with the 6-digit code from Settings, connect over TLS, then
 * run the few fixed shell commands the setup needs ([SetupCommands]).
 *
 * Security: the adb private key lives only in app-private storage (encrypted with an Android Keystore
 * key), is never exported or logged, and [forget] deletes it. Pairing codes and command output are never
 * logged. [run] refuses any command outside [SetupCommands.ALLOWED]; prefer the typed functions below.
 * The phone's implementation is [AndroidSetupShell.create]; the logic itself is [AdbSetupShell].
 */
interface SetupShell {
    /** Discovers the pairing service via mDNS (_adb-tls-pairing._tcp on this device) unless [port] is given; pairs with the 6-digit code. */
    suspend fun pair(code: String, port: Int? = null): PairResult

    /** Finds this device's _adb-tls-connect._tcp service via mDNS and connects to it on localhost over TLS. */
    suspend fun connect(): ConnectResult

    /** Runs one of [SetupCommands.ALLOWED]. Anything else returns [ShellResult.Refused]. */
    suspend fun run(command: String): ShellResult

    /** Closes any connection and deletes this app's adb key and pairing state, after any command in flight. */
    suspend fun forget()
}

sealed interface PairResult {
    data object Ok : PairResult
    data object WrongCode : PairResult
    /** No pairing service on this phone: the "Pair device with pairing code" dialog is not open. */
    data object NotFound : PairResult
    data class Failed(val message: String) : PairResult
}

sealed interface ConnectResult {
    data object Ok : ConnectResult
    /** This app's key is not (or no longer) paired with this phone. */
    data object NotPaired : ConnectResult
    /** No connect service on this phone: Wireless debugging is off or not on Wi-Fi. */
    data object NotFound : ConnectResult
    data class Failed(val message: String) : ConnectResult
}

sealed interface ShellResult {
    data class Output(val stdout: String, val exitCode: Int) : ShellResult
    data object NotConnected : ShellResult
    /** The command is not one of [SetupCommands.ALLOWED]; nothing was sent. */
    data object Refused : ShellResult
    data class Failed(val message: String) : ShellResult
}

/** Thrown by the typed functions when the shell could not run the command. */
class SetupShellException(val result: ShellResult) : Exception("setup shell: ${result::class.simpleName}")

private suspend fun SetupShell.output(command: String): ShellResult.Output {
    val result = run(command)
    return result as? ShellResult.Output ?: throw SetupShellException(result)
}

/** Accounts on every user of the phone (Device Owner needs none). */
suspend fun SetupShell.listAccounts(): List<AccountEntry> =
    SetupParsers.accounts(output(SetupCommands.DUMPSYS_ACCOUNT).stdout)

/** Number of users, including Xiaomi's Second space and other work or clone profiles. */
suspend fun SetupShell.userCount(): Int = SetupParsers.userCount(output(SetupCommands.LIST_USERS).stdout)

/** The current Device Owner admin component (`package/.Receiver`), or null when there is none. */
suspend fun SetupShell.deviceOwner(): String? = SetupParsers.deviceOwner(output(SetupCommands.LIST_OWNERS).stdout)

suspend fun SetupShell.setDeviceOwner(): DeviceOwnerResult {
    val out = output(SetupCommands.SET_DEVICE_OWNER)
    return SetupParsers.deviceOwnerResult(out.stdout, out.exitCode)
}

/** Lets Novrin read app usage (fun time); the exit code, 0 on success. */
suspend fun SetupShell.allowUsageAccess(): Int = output(SetupCommands.ALLOW_USAGE_ACCESS).exitCode

/** Whether Wireless debugging is on (`adb_wifi_enabled`). */
suspend fun SetupShell.wirelessDebuggingEnabled(): Boolean =
    output(SetupCommands.GET_ADB_WIFI).stdout.trim() == "1"

/** Turns Wireless debugging off once setup is done, closing the adb door again. */
suspend fun SetupShell.disableWirelessDebugging() {
    output(SetupCommands.DISABLE_ADB_WIFI)
}
