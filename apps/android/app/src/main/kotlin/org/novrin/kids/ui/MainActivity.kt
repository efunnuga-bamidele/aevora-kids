package org.novrin.kids.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings.ACTION_ADD_ACCOUNT
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
import android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS
import android.provider.Settings.ACTION_SETTINGS
import android.provider.Settings.ACTION_SYNC_SETTINGS
import android.provider.Settings.EXTRA_ACCOUNT_TYPES
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.novrin.kids.policy.PhoneSchedule
import org.novrin.kids.policy.ScheduleStatus
import org.novrin.kids.policy.Protection
import org.novrin.kids.policy.SetupModeWorker
import org.novrin.kids.setup.ALLOW_LOCAL_NETWORK
import org.novrin.kids.setup.LOCAL_NETWORK_PERMISSION_SDK
import org.novrin.kids.setup.PairingCodeNotification
import org.novrin.kids.setup.StoreSetupNotes
import org.novrin.kids.setup.setupChecklist
import org.novrin.kids.store.EnrolmentState
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import org.novrin.kids.store.StoreUnreadableException
import org.novrin.kids.sync.Enroller
import org.novrin.kids.sync.AskResult
import org.novrin.kids.sync.InstallAsk
import org.novrin.kids.sync.SyncWorker

data class Status(
    val deviceOwner: Boolean,
    val uninstallBlocked: Boolean,
    val protections: List<Pair<Protection, Boolean>>,
    val enrolment: EnrolmentState,
    val parentNumbers: Int,
    val parentNumbersMissing: Boolean,
    val smsPermission: Boolean,
    val locked: Boolean,
    val bedtime: Boolean,
    /** Whether setup mode lifts USB debugging and account changes ([Settings.isSetupMode]). */
    val setupMode: Boolean = false,
    /** [Settings.setupModeUntil]; 0 when none. */
    val setupModeUntil: Long = 0L,
    /** A `release` command removed Novrin's control ([Settings.released]); the screen offers to uninstall. */
    val released: Boolean = false,
    /** Show the "Set up this phone" card that opens the on-phone setup checklist. */
    val offerPhoneSetup: Boolean = false,
    /** A BEDTIME command in force ([Settings.bedtimeUntil]), Africa/Lagos. */
    val bedtimeUntil: java.time.LocalDateTime? = null,
    /** The schedule now ([PolicyManager.scheduleStatus]); null when not applied (not Device Owner). */
    val schedule: ScheduleStatus? = null,
    /** A setup code from the QR setup waits to be redeemed by the sync job ([Settings.pendingEnrolCode]). */
    val enrolCodeWaiting: Boolean = false,
)

/** The checklist is offered until Novrin is Device Owner, and after that only while accounts wait to be signed back in. */
fun offerPhoneSetup(deviceOwner: Boolean, released: Boolean, accountsWaiting: Boolean): Boolean =
    !released && (!deviceOwner || accountsWaiting)

// TODO(slice: study UI): this status screen becomes the parent-settings page behind the PIN / offline code.
class MainActivity : ComponentActivity() {
    private companion object {
        const val TAG = "NovrinUi"
    }

    private var status by mutableStateOf<Status?>(null)
    private var showSetup by mutableStateOf(false)
    private var resumes by mutableIntStateOf(0)
    private val checklist by lazy { setupChecklist(this) }
    private val scope = MainScope()
    /** App-wide, not this screen's: the code box keeps working after this activity is gone. */
    private val pairingNotice by lazy { PairingCodeNotification.get(this) }
    private var permissionAnswer: CompletableDeferred<Map<String, Boolean>>? = null
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        permissionAnswer?.complete(answers)
        permissionAnswer = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            NovrinKidsTheme {
                // Until the first refresh the window background (the same cream) shows, so there is no flash.
                if (showSetup) {
                    SetupScreen(setupActions(), resumes)
                } else {
                    status?.let { StatusScreen(it, ::enrol, ::uninstall, ::askInstall) { showSetup = true } }
                }
            }
        }
    }

    /** "Ask to install an app": queues the ask off the main thread, then syncs so the parent sees it soon. */
    private suspend fun askInstall(name: String, pkg: String): AskResult {
        val result = try {
            withContext(Dispatchers.IO) { InstallAsk.ask(Settings(KeystoreStore(this@MainActivity)), name, pkg, System.currentTimeMillis()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Log.w(TAG, "install ask not saved", e)
            AskResult("Could not save that. Try again.", ok = false)
        }
        if (result.ok) SyncWorker.syncNow(this)
        return result
    }

    /** "Enter setup code": redeems the code off the main thread, then refreshes the screen and syncs. */
    private suspend fun enrol(code: String): SetupResult {
        val outcome = try {
            withContext(Dispatchers.IO) {
                val settings = Settings(KeystoreStore(this@MainActivity))
                val outcome = Enroller(SyncWorker.backend(settings), settings).enrol(code, Build.MODEL)
                // Enrolment starts an hour of setup mode; refresh() below re-applies the protections.
                if (outcome == Enroller.Outcome.ENROLLED) SetupModeWorker.scheduleEnd(this@MainActivity, settings.setupModeUntil)
                outcome
            }
        } catch (e: StoreUnreadableException) {
            Enroller.Outcome.STORE_UNREADABLE
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // e.g. the store could not write a value. Shown instead of crashing the app.
            Log.w(TAG, "enrolment failed", e)
            return SetupResult("Could not save the setup on this phone. Try again; if it keeps failing, set the phone up again.", ok = false)
        }
        if (outcome == Enroller.Outcome.ENROLLED) {
            SyncWorker.syncNow(this)
            refresh()
        }
        return enrolResult(outcome)
    }

    private fun setupActions() = SetupActions(
        refresh = { withContext(Dispatchers.IO) { checklist.refresh() } },
        // Denied: the checklist refuses to pair and says how to allow it (ALLOW_LOCAL_NETWORK under the step).
        pair = { code -> askPermissions(localNetworkPermission()); withContext(Dispatchers.IO) { checklist.pair(code) } },
        pairInNotification = ::showPairingNotice,
        makeManager = { withContext(Dispatchers.IO) { checklist.makeManager() }.also { refresh() } },
        setXiaomiDone = { done -> withContext(Dispatchers.IO) { checklist.setXiaomiDone(done) } },
        finishRestore = { withContext(Dispatchers.IO) { checklist.finishRestore() } },
        open = ::openSettings,
        addAccount = { type ->
            open(Intent(ACTION_ADD_ACCOUNT).putExtra(EXTRA_ACCOUNT_TYPES, arrayOf(type)), Intent(ACTION_SYNC_SETTINGS))
        },
        enrol = ::enrol,
        back = {
            showSetup = false
            refresh()
        },
    )

    /** ACCESS_LOCAL_NETWORK on Android 17+, where finding Wireless debugging needs it; nothing before. */
    private fun localNetworkPermission(): List<String> =
        if (Build.VERSION.SDK_INT >= LOCAL_NETWORK_PERMISSION_SDK) listOf(Manifest.permission.ACCESS_LOCAL_NETWORK) else emptyList()

    /** Asks in one dialog for those of [permissions] not yet granted. True for each one granted afterwards. */
    private suspend fun askPermissions(permissions: List<String>): Map<String, Boolean> {
        val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        val answers = if (missing.isEmpty()) emptyMap() else CompletableDeferred<Map<String, Boolean>>().also {
            permissionAnswer = it
            permissionLauncher.launch(missing.toTypedArray())
        }.await()
        return permissions.associateWith { it !in missing || answers[it] == true }
    }

    /**
     * "Show code box in notifications": asks the first time for the notification permission (Android 13+) and, in the
     * same dialog, the local network one (Android 17+), then shows the box. Without the local network permission the
     * code could not be paired, so the box is not shown.
     */
    private suspend fun showPairingNotice(): String {
        val notifications =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        val granted = askPermissions(notifications + localNetworkPermission())
        if (localNetworkPermission().any { granted[it] != true }) return ALLOW_LOCAL_NETWORK
        val allowed = notifications.all { granted[it] == true }
        return if (allowed && pairingNotice.show()) {
            "The code box is in your notifications. Now open Developer options."
        } else {
            "Notifications are off for Novrin. Type the code below instead."
        }
    }

    private fun openSettings(page: SettingsPage) {
        val action = when (page) {
            SettingsPage.ABOUT_PHONE -> ACTION_DEVICE_INFO_SETTINGS
            SettingsPage.DEVELOPER_OPTIONS -> ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            SettingsPage.ACCOUNTS -> ACTION_SYNC_SETTINGS
            // No public constant; the Users page exists on stock Android, MIUI and XOS.
            SettingsPage.USERS -> "android.settings.USER_SETTINGS"
        }
        open(Intent(action), Intent(ACTION_SETTINGS))
    }

    /** Starts [intent], or [fallback] if the phone has no such screen. */
    private fun open(intent: Intent, fallback: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            startActivity(fallback)
        }
    }

    /** Opens the system uninstall screen for this app; the app's details page if that screen is missing. */
    private fun uninstall() {
        val pkg = Uri.fromParts("package", packageName, null)
        try {
            startActivity(Intent(Intent.ACTION_DELETE, pkg))
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
        }
    }

    override fun onResume() {
        super.onResume()
        pairingNotice.dismissIfPaired()
        resumes++
        refresh()
        // An on-phone setup cut short after Novrin became Device Owner is finished here (no-op otherwise).
        scope.launch { if (withContext(Dispatchers.IO) { checklist.finishSetup() }) refresh() }
    }

    override fun onDestroy() {
        // The pairing notice is left alone: a code typed in it is paired without this activity.
        scope.cancel()
        super.onDestroy()
    }

    private fun refresh() {
        val settings = Settings(KeystoreStore(this))
        val policy = PhoneSchedule.policy(this, settings)
        // Re-apply on every open so the flags and the device agree (no-op unless Device Owner).
        policy.applyProtections()
        policy.grantSmsPermission()
        policy.grantNotificationPermission()
        // Device Owner: pairing is over, so the code box goes and stops listening.
        if (policy.isDeviceOwner) pairingNotice.cancel()
        val active = policy.activeProtections()
        val base = Status(
            deviceOwner = policy.isDeviceOwner,
            uninstallBlocked = policy.isUninstallBlocked(),
            protections = Protection.entries.map { it to (it in active) },
            enrolment = EnrolmentState.STORE_UNREADABLE,
            parentNumbers = 0,
            parentNumbersMissing = false,
            smsPermission = checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED,
            locked = false,
            bedtime = false,
        )
        status = try {
            base.copy(
                enrolment = settings.enrolmentState,
                parentNumbers = settings.parentNumbers.size,
                parentNumbersMissing = settings.parentNumbersMissing,
                locked = settings.locked,
                bedtime = settings.bedtime,
                bedtimeUntil = settings.bedtimeUntil,
                schedule = policy.scheduleStatus,
                setupMode = settings.isSetupMode(System.currentTimeMillis()),
                setupModeUntil = settings.setupModeUntil,
                released = settings.released,
                enrolCodeWaiting = settings.pendingEnrolCode != null,
                offerPhoneSetup = offerPhoneSetup(
                    base.deviceOwner, settings.released, StoreSetupNotes(KeystoreStore(this)).savedAccounts != null,
                ),
            )
        } catch (e: StoreUnreadableException) {
            base
        }
    }
}
