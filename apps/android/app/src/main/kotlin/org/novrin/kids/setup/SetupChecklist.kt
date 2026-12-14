package org.novrin.kids.setup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.novrin.kids.setup.adb.AccountEntry
import org.novrin.kids.setup.adb.ConnectResult
import org.novrin.kids.setup.adb.DeviceOwnerResult
import org.novrin.kids.setup.adb.PairResult
import org.novrin.kids.setup.adb.SetupShell
import org.novrin.kids.setup.adb.SetupShellException
import org.novrin.kids.setup.adb.ShellResult
import org.novrin.kids.setup.adb.allowUsageAccess
import org.novrin.kids.setup.adb.disableWirelessDebugging
import org.novrin.kids.setup.adb.listAccounts
import org.novrin.kids.setup.adb.setDeviceOwner
import org.novrin.kids.setup.adb.userCount

/** The on-phone setup steps, in the order they are shown. [XIAOMI] is shown only on Xiaomi, Redmi and POCO phones. */
enum class StepId { ANDROID_VERSION, XIAOMI, DEVELOPER_OPTIONS, WIRELESS_DEBUGGING, ACCOUNTS, ONE_USER, MAKE_MANAGER, SIGN_BACK_IN, LINK_PARENT }

enum class StepStatus { TODO, DONE, BLOCKED }

/** One line of the checklist: its state and a short reason shown under its title. */
data class Step(val id: StepId, val status: StepStatus, val reason: String)

/** An account saved before setup, and whether it is signed in again. */
data class RestoreRow(val account: AccountEntry, val back: Boolean)

/** Words shown after an action (pairing, making Novrin the manager), under the step it belongs to. */
data class StepMessage(val step: StepId, val text: String, val ok: Boolean)

data class Checklist(
    val steps: List<Step>,
    /** Accounts still signed in (the accounts step); empty when unknown. */
    val accounts: List<AccountEntry> = emptyList(),
    /** The saved accounts with live ticks (the sign-back-in step). */
    val restore: List<RestoreRow> = emptyList(),
    val message: StepMessage? = null,
) {
    fun step(id: StepId): Step? = steps.firstOrNull { it.id == id }

    /** The "Make Novrin the phone manager" button may be pressed. */
    val managerEnabled: Boolean get() = step(StepId.MAKE_MANAGER)?.status == StepStatus.TODO
}

/** What the checklist reads from the phone itself (not through the debugging connection). */
interface SetupDevice {
    val sdkInt: Int
    val isXiaomi: Boolean
    fun developerOptionsOn(): Boolean
    fun isDeviceOwner(): Boolean
    fun isEnrolled(): Boolean

    /**
     * Novrin holds ACCESS_LOCAL_NETWORK, which finding Wireless debugging (network service discovery) needs from
     * Android 17 ([LOCAL_NETWORK_PERMISSION_SDK]). Only asked about on those versions ([needsLocalNetworkPermission]).
     */
    fun localNetworkGranted(): Boolean

    /** Accounts this app can see. Complete only once Novrin is Device Owner, which sees every account. */
    fun visibleAccounts(): List<AccountEntry>

    /** Novrin just became Device Owner: start the setup-mode hour and apply the protections. */
    fun onDeviceOwner()

    /**
     * As Device Owner, sets the restriction that turns USB and Wireless debugging off: the fallback when the debugging
     * connection cannot switch Wireless debugging off itself. Setup mode lifts the restriction again ([onDeviceOwner]
     * re-applies the protections); debugging stays off until someone turns it back on.
     */
    fun turnOffDebugging()
}

/** The checklist's own notes, kept in app-private storage until setup finishes. Never passwords. */
interface SetupNotes {
    /** The accounts listed the first time the connection could list them; null before that. */
    var savedAccounts: List<AccountEntry>?
    /** The grown-up ticked the Xiaomi step. */
    var xiaomiDone: Boolean
    /**
     * Set just before `dpm set-device-owner` runs and cleared once the end of setup (Wireless debugging off, key
     * deleted, setup mode started) is done, so an attempt cut short is finished later. Not cleared by [clear].
     */
    var cleanupPending: Boolean
    fun clear()
}

/** Everything [buildSteps] decides from. */
data class SetupFacts(
    val sdkInt: Int,
    val xiaomi: Boolean,
    val xiaomiDone: Boolean,
    val developerOptions: Boolean,
    val deviceOwner: Boolean,
    val enrolled: Boolean,
    /** Android 17+ without ACCESS_LOCAL_NETWORK: Wireless debugging cannot be found, so it is not looked for. */
    val localNetworkMissing: Boolean = false,
    /** Null when not tried (Developer options off, phone too old, or already Device Owner). */
    val connect: ConnectResult? = null,
    val accounts: List<AccountEntry>? = null,
    val users: Int? = null,
    val saved: List<AccountEntry>? = null,
    val visible: List<AccountEntry> = emptyList(),
)

/** Wireless debugging (with pairing codes) arrived in Android 11. */
const val MIN_SDK_FOR_PHONE_SETUP = 30

/** Android 17 (API 37) asks for ACCESS_LOCAL_NETWORK before an app may discover services on the network. */
const val LOCAL_NETWORK_PERMISSION_SDK = 37

/** Shown when [SetupDevice.localNetworkGranted] is missing: under the Wireless debugging step, its buttons, and the notification. */
const val ALLOW_LOCAL_NETWORK =
    "Allow Novrin to find devices on this network (Settings → Apps → Novrin Kids → Permissions), then try again."

/** Pairing and connecting would find nothing: Android 17+ and ACCESS_LOCAL_NETWORK not granted. */
fun SetupDevice.needsLocalNetworkPermission(): Boolean = sdkInt >= LOCAL_NETWORK_PERMISSION_SDK && !localNetworkGranted()

fun buildSteps(f: SetupFacts): List<Step> {
    val steps = mutableListOf<Step>()
    fun add(id: StepId, status: StepStatus, reason: String) { steps += Step(id, status, reason) }
    if (f.deviceOwner) {
        add(StepId.ANDROID_VERSION, StepStatus.DONE, "Yes")
        if (f.xiaomi) add(StepId.XIAOMI, StepStatus.DONE, "Done")
        add(StepId.DEVELOPER_OPTIONS, StepStatus.DONE, "Done")
        add(StepId.WIRELESS_DEBUGGING, StepStatus.DONE, "Done")
        add(StepId.ACCOUNTS, StepStatus.DONE, "Done")
        add(StepId.ONE_USER, StepStatus.DONE, "Done")
        add(StepId.MAKE_MANAGER, StepStatus.DONE, "Novrin looks after this phone. You can switch Wireless debugging off now.")
    } else if (f.sdkInt < MIN_SDK_FOR_PHONE_SETUP) {
        add(StepId.ANDROID_VERSION, StepStatus.BLOCKED, "This phone has Android 10 or older. Use the laptop setup instead.")
        val tooOld = "Needs Android 11 or newer"
        if (f.xiaomi) add(StepId.XIAOMI, StepStatus.BLOCKED, tooOld)
        for (id in listOf(StepId.DEVELOPER_OPTIONS, StepId.WIRELESS_DEBUGGING, StepId.ACCOUNTS, StepId.ONE_USER, StepId.MAKE_MANAGER)) {
            add(id, StepStatus.BLOCKED, tooOld)
        }
    } else {
        add(StepId.ANDROID_VERSION, StepStatus.DONE, "Yes")
        if (f.xiaomi) {
            add(StepId.XIAOMI, if (f.xiaomiDone) StepStatus.DONE else StepStatus.TODO, if (f.xiaomiDone) "Done" else "Not ticked yet")
        }
        if (f.developerOptions) add(StepId.DEVELOPER_OPTIONS, StepStatus.DONE, "On")
        else add(StepId.DEVELOPER_OPTIONS, StepStatus.TODO, "Off")
        when {
            !f.developerOptions -> add(StepId.WIRELESS_DEBUGGING, StepStatus.BLOCKED, "Turn on Developer options first")
            f.localNetworkMissing -> add(StepId.WIRELESS_DEBUGGING, StepStatus.TODO, ALLOW_LOCAL_NETWORK)
            else -> when (val c = f.connect) {
                ConnectResult.Ok -> add(StepId.WIRELESS_DEBUGGING, StepStatus.DONE, "Connected")
                ConnectResult.NotPaired, null -> add(StepId.WIRELESS_DEBUGGING, StepStatus.TODO, "Not paired yet")
                ConnectResult.NotFound -> add(StepId.WIRELESS_DEBUGGING, StepStatus.TODO, "Wireless debugging is off, or Wi-Fi is off")
                is ConnectResult.Failed -> add(StepId.WIRELESS_DEBUGGING, StepStatus.TODO, "Could not connect: ${c.message}")
            }
        }
        val accounts = f.accounts
        when {
            accounts == null -> add(StepId.ACCOUNTS, StepStatus.BLOCKED, "Connect Wireless debugging first")
            // The Xiaomi switches need the Mi account signed in, so they come before any signing out.
            f.xiaomi && !f.xiaomiDone -> add(StepId.ACCOUNTS, StepStatus.BLOCKED, "Do the Xiaomi step first, while your Mi account is signed in")
            accounts.isEmpty() -> add(StepId.ACCOUNTS, StepStatus.DONE, "No accounts left")
            else -> add(StepId.ACCOUNTS, StepStatus.TODO, plural(accounts.size, "account") + " left")
        }
        val users = f.users
        when {
            users == null -> add(StepId.ONE_USER, StepStatus.BLOCKED, "Connect Wireless debugging first")
            users <= 1 -> add(StepId.ONE_USER, StepStatus.DONE, "Only one user")
            else -> add(StepId.ONE_USER, StepStatus.TODO, "$users users on this phone")
        }
        // Every step above must be done: Android refuses a phone with accounts or other users anyway.
        if (steps.all { it.status == StepStatus.DONE }) add(StepId.MAKE_MANAGER, StepStatus.TODO, "Ready")
        else add(StepId.MAKE_MANAGER, StepStatus.BLOCKED, "Finish the steps above first")
    }

    val saved = f.saved
    when {
        !f.deviceOwner -> add(StepId.SIGN_BACK_IN, StepStatus.BLOCKED, "After Novrin is the phone manager")
        saved.isNullOrEmpty() -> add(StepId.SIGN_BACK_IN, StepStatus.DONE, "Nothing left to sign back in")
        else -> {
            val missing = saved.count { it !in f.visible }
            if (missing == 0) add(StepId.SIGN_BACK_IN, StepStatus.DONE, "All accounts are back")
            else add(StepId.SIGN_BACK_IN, StepStatus.TODO, "$missing to go")
        }
    }
    when {
        f.enrolled -> add(StepId.LINK_PARENT, StepStatus.DONE, "Linked")
        !f.deviceOwner -> add(StepId.LINK_PARENT, StepStatus.BLOCKED, "After Novrin is the phone manager")
        else -> add(StepId.LINK_PARENT, StepStatus.TODO, "Not linked yet")
    }
    return steps
}

private fun shellProblem(r: ShellResult): String = when (r) {
    ShellResult.NotConnected -> "the debugging connection dropped"
    ShellResult.Refused -> "command refused"
    is ShellResult.Failed -> r.message
    is ShellResult.Output -> "exit code ${r.exitCode}"
}

private fun plural(n: Int, word: String) = if (n == 1) "1 $word" else "$n ${word}s"

/** A plain name for an account type, as Settings shows it; the raw type when unknown. */
fun accountLabel(type: String): String = when {
    type == "com.google" -> "Google"
    type.startsWith("com.whatsapp") -> "WhatsApp"
    type.startsWith("com.xiaomi") -> "Mi account"
    type.startsWith("com.facebook") -> "Facebook"
    else -> type
}

/** Xiaomi sells phones as Xiaomi, Redmi and POCO; all run MIUI or HyperOS with the extra debugging switches. */
fun isXiaomiFamily(manufacturer: String, brand: String): Boolean =
    listOf(manufacturer, brand).any { it.trim().lowercase() in setOf("xiaomi", "redmi", "poco") }

/** What to tell a grown-up after "Make Novrin the phone manager". */
fun ownerMessage(r: DeviceOwnerResult): String = when (r) {
    DeviceOwnerResult.Ok -> "Done! Novrin now looks after this phone. Next, sign your accounts back in."
    DeviceOwnerResult.AccountsPresent ->
        "An account is still signed in. Go back to \"Sign out of every account\", tap Check again, then try once more."
    DeviceOwnerResult.UsersPresent ->
        "This phone still has another user, a guest or Second space. Remove it, then try again."
    DeviceOwnerResult.OwnerAlreadySet ->
        "Another app already manages this phone. Remove it, or reset the phone, then use the laptop setup."
    DeviceOwnerResult.XiaomiSecuritySettingNeeded ->
        "Xiaomi needs \"USB debugging (Security settings)\" on. Sign your Mi account in, turn that switch on in " +
            "Developer options, sign the Mi account out again, then try again."
    is DeviceOwnerResult.Failed -> "That did not work (${r.message}). Tap Refresh and try again, or use the laptop setup."
}

fun pairMessage(r: PairResult): String = when (r) {
    PairResult.Ok -> "Paired."
    PairResult.WrongCode -> "That code did not work. Check the 6 numbers and try again."
    PairResult.NotFound -> "Could not find the pairing screen. Keep the pairing code showing and try again."
    is PairResult.Failed -> "Pairing did not work (${r.message}). Try again."
}

/**
 * The on-phone setup checklist: reads the phone and the Wireless debugging connection ([SetupShell]) and says
 * which step is next. Holds no Android types, so it is tested on the JVM.
 */
class SetupChecklist(
    private val shell: SetupShell,
    private val notes: SetupNotes,
    private val device: SetupDevice,
) {
    private val finishing = Mutex()

    /** Re-evaluates every step. Lists the accounts once a connection is up, saving the first list for later. */
    suspend fun refresh(message: StepMessage? = null): Checklist {
        finishSetup()
        val f = facts()
        val restore = f.saved.orEmpty().map { RestoreRow(it, it in f.visible) }
        val checklist = Checklist(buildSteps(f), f.accounts.orEmpty(), restore, message)
        // Setup is finished for the saved list once every account is back: forget it.
        if (f.deviceOwner && f.saved != null && restore.all { it.back }) notes.clear()
        return checklist
    }

    private suspend fun facts(): SetupFacts {
        val owner = device.isDeviceOwner()
        val base = SetupFacts(
            sdkInt = device.sdkInt,
            xiaomi = device.isXiaomi,
            xiaomiDone = notes.xiaomiDone,
            developerOptions = device.developerOptionsOn(),
            deviceOwner = owner,
            enrolled = device.isEnrolled(),
        )
        if (owner) return base.copy(saved = notes.savedAccounts, visible = device.visibleAccounts())
        if (base.sdkInt < MIN_SDK_FOR_PHONE_SETUP || !base.developerOptions) return base.copy(saved = notes.savedAccounts)
        // Connecting discovers the connect port first; without the permission that waits 8 s and finds nothing.
        if (device.needsLocalNetworkPermission()) return base.copy(localNetworkMissing = true, saved = notes.savedAccounts)
        val connect = shell.connect()
        if (connect != ConnectResult.Ok) return base.copy(connect = connect, saved = notes.savedAccounts)
        val accounts = orNull { shell.listAccounts() }
        if (accounts != null && notes.savedAccounts == null) notes.savedAccounts = accounts
        return base.copy(connect = connect, accounts = accounts, users = orNull { shell.userCount() }, saved = notes.savedAccounts)
    }

    /** A command that could not run (the connection dropped) reads as "not known", which blocks the later steps. */
    private suspend fun <T> orNull(block: suspend () -> T): T? = try {
        block()
    } catch (e: SetupShellException) {
        null
    }

    suspend fun pair(code: String, port: Int? = null): Checklist {
        // Pairing after setup would make an adb key that nothing deletes.
        if (device.isDeviceOwner()) {
            return refresh(StepMessage(StepId.WIRELESS_DEBUGGING, "Novrin already looks after this phone. No pairing needed.", ok = false))
        }
        // Android 17+: discovery would find nothing without the permission, so the grown-up is told how to allow it.
        if (device.needsLocalNetworkPermission()) {
            return refresh(StepMessage(StepId.WIRELESS_DEBUGGING, ALLOW_LOCAL_NETWORK, ok = false))
        }
        val r = shell.pair(code.trim(), port)
        return refresh(StepMessage(StepId.WIRELESS_DEBUGGING, pairMessage(r), r == PairResult.Ok))
    }

    /**
     * Makes Novrin Device Owner if every earlier step is done (checked afresh: an app may have signed itself back
     * in). Success is what Android says ([SetupDevice.isDeviceOwner]), not the words dpm printed: the stream may drop
     * after dpm succeeded, and only a real Device Owner is told "Done". On success Wireless debugging is switched off,
     * the debugging connection and its key are forgotten, and setup mode starts ([finishSetup] does it later if this
     * is cut short).
     */
    suspend fun makeManager(): Checklist {
        val before = refresh()
        if (!before.managerEnabled) {
            return before.copy(message = StepMessage(StepId.MAKE_MANAGER, "Finish the steps above first.", ok = false))
        }
        notes.cleanupPending = true
        val parsed = try {
            shell.setDeviceOwner()
        } catch (e: SetupShellException) {
            DeviceOwnerResult.Failed(shellProblem(e.result))
        }
        val owner = device.isDeviceOwner()
        if (owner) finishing.withLock { if (notes.cleanupPending) finish(connected = true) } else notes.cleanupPending = false
        val r = when {
            owner -> DeviceOwnerResult.Ok
            parsed == DeviceOwnerResult.Ok -> DeviceOwnerResult.Failed("Android did not make Novrin the manager")
            else -> parsed
        }
        // Xiaomi refused: the switches were not on after all, so the Xiaomi step needs doing again.
        if (r == DeviceOwnerResult.XiaomiSecuritySettingNeeded) notes.xiaomiDone = false
        return refresh(StepMessage(StepId.MAKE_MANAGER, ownerMessage(r), r == DeviceOwnerResult.Ok))
    }

    /**
     * Finishes a [makeManager] that made Novrin Device Owner but stopped before the end (the process died, or the
     * stream dropped after dpm succeeded): Wireless debugging off, key deleted, setup mode started. Runs once; true
     * when it ran. Called by [refresh] and when the app opens.
     */
    suspend fun finishSetup(): Boolean = finishing.withLock {
        if (!notes.cleanupPending || !device.isDeviceOwner()) return@withLock false
        finish(connected = false)
        true
    }

    /** Called holding [finishing]. The marker is cleared last, so a run cut short is finished again next time. */
    private suspend fun finish(connected: Boolean) {
        // The adb door closes again before the key that opens it is deleted (forget makes the shell unusable).
        val off = try {
            (connected || shell.connect() == ConnectResult.Ok) && run {
                grantUsageAccess()
                shell.disableWirelessDebugging()
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // adbd may drop the connection as it turns itself off; the restriction below makes sure.
            false
        }
        if (!off) device.turnOffDebugging()
        shell.forget()
        device.onDeviceOwner()
        notes.cleanupPending = false
    }

    /** Usage access (fun time) while debugging is still on. Its failure never fails setup: fun time then counts 0 used. */
    private suspend fun grantUsageAccess() {
        try {
            val exit = shell.allowUsageAccess()
            if (exit != 0) org.novrin.kids.policy.PolicyLog.info("usage access: appops exited with $exit")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            org.novrin.kids.policy.PolicyLog.info("usage access: $e")
        }
    }

    suspend fun setXiaomiDone(done: Boolean): Checklist {
        notes.xiaomiDone = done
        return refresh()
    }

    /** The grown-up has signed back in all they want: forget the saved list. */
    suspend fun finishRestore(): Checklist {
        notes.clear()
        return refresh()
    }
}
