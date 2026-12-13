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
import org.novrin.kids.policy.AndroidDevicePolicyGateway
import org.novrin.kids.policy.PolicyManager
import org.novrin.kids.policy.Protection
import org.novrin.kids.policy.SetupModeWorker
import org.novrin.kids.setup.AndroidSetupDevice
import org.novrin.kids.setup.PairingCodeNotification
import org.novrin.kids.setup.SetupChecklist
import org.novrin.kids.setup.StoreSetupNotes
import org.novrin.kids.setup.setupShell
import org.novrin.kids.store.EnrolmentState
import org.novrin.kids.store.KeystoreStore
import org.novrin.kids.store.Settings
import org.novrin.kids.store.StoreUnreadableException
import org.novrin.kids.sync.Enroller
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
    private val checklist by lazy {
        SetupChecklist(setupShell(this), StoreSetupNotes(KeystoreStore(this)), AndroidSetupDevice(this))
    }
    /** Runs the pairing typed in the notification while Settings is in front (this activity is stopped, not gone). */
    private val scope = MainScope()
    private val pairingNotice by lazy {
        PairingCodeNotification(this, scope) { code -> withContext(Dispatchers.IO) { checklist.pair(code) } }
    }
    private var permissionAnswer: CompletableDeferred<Boolean>? = null
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionAnswer?.complete(granted)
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
                    status?.let { StatusScreen(it, ::enrol, ::uninstall) { showSetup = true } }
                }
            }
        }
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
        return when (outcome) {
            Enroller.Outcome.ENROLLED -> SetupResult("Set up. This phone is now linked.", ok = true)
            Enroller.Outcome.ALREADY_ENROLLED -> SetupResult("This phone is already set up.", ok = true)
            Enroller.Outcome.BAD_CODE -> SetupResult("That code is wrong, used or expired. Ask for a new one in Novrin Parent.", ok = false)
            Enroller.Outcome.TRY_LATER -> SetupResult("Too many tries. Wait 10 minutes and try again.", ok = false)
            Enroller.Outcome.OFFLINE -> SetupResult("No internet. Connect and try again.", ok = false)
            Enroller.Outcome.SERVER_ERROR -> SetupResult("The server did not answer properly. Try again later.", ok = false)
            Enroller.Outcome.STORE_UNREADABLE -> SetupResult("Settings unreadable; this phone cannot be set up.", ok = false)
        }
    }

    private fun setupActions() = SetupActions(
        refresh = { withContext(Dispatchers.IO) { checklist.refresh() } },
        pair = { code -> withContext(Dispatchers.IO) { checklist.pair(code) } },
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

    /** "Show code box in notifications": asks for the permission (Android 13+) the first time, then shows the box. */
    private suspend fun showPairingNotice(): String {
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED ||
            CompletableDeferred<Boolean>().also {
                permissionAnswer = it
                askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }.await()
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
        pairingNotice.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun refresh() {
        val settings = Settings(KeystoreStore(this))
        val policy = PolicyManager(AndroidDevicePolicyGateway(this), settings)
        // Re-apply on every open so the flags and the device agree (no-op unless Device Owner).
        policy.applyProtections()
        policy.grantSmsPermission()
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
                setupMode = settings.isSetupMode(System.currentTimeMillis()),
                setupModeUntil = settings.setupModeUntil,
                released = settings.released,
                offerPhoneSetup = offerPhoneSetup(
                    base.deviceOwner, settings.released, StoreSetupNotes(KeystoreStore(this)).savedAccounts != null,
                ),
            )
        } catch (e: StoreUnreadableException) {
            base
        }
    }
}
