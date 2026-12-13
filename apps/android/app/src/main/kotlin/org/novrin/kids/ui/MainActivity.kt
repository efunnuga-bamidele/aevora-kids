package org.novrin.kids.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.novrin.kids.policy.AndroidDevicePolicyGateway
import org.novrin.kids.policy.PolicyManager
import org.novrin.kids.policy.Protection
import org.novrin.kids.policy.SetupModeWorker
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
)

// TODO(slice: study UI): this status screen becomes the parent-settings page behind the PIN / offline code.
class MainActivity : ComponentActivity() {
    private companion object {
        const val TAG = "NovrinUi"
    }

    private var status by mutableStateOf<Status?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            NovrinKidsTheme {
                // Until the first refresh the window background (the same cream) shows, so there is no flash.
                status?.let { StatusScreen(it, ::enrol, ::uninstall) }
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
        refresh()
    }

    private fun refresh() {
        val settings = Settings(KeystoreStore(this))
        val policy = PolicyManager(AndroidDevicePolicyGateway(this), settings)
        // Re-apply on every open so the flags and the device agree (no-op unless Device Owner).
        policy.applyProtections()
        policy.grantSmsPermission()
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
            )
        } catch (e: StoreUnreadableException) {
            base
        }
    }
}
