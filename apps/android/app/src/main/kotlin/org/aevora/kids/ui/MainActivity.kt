package org.aevora.kids.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.aevora.kids.policy.AndroidDevicePolicyGateway
import org.aevora.kids.policy.PolicyManager
import org.aevora.kids.policy.Protection
import org.aevora.kids.store.EnrolmentState
import org.aevora.kids.store.KeystoreStore
import org.aevora.kids.store.Settings
import org.aevora.kids.store.StoreUnreadableException
import org.aevora.kids.sync.Enroller
import org.aevora.kids.sync.SyncWorker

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
)

// TODO(slice: study UI): this status screen becomes the parent-settings page behind the PIN / offline code.
class MainActivity : ComponentActivity() {
    private companion object {
        const val TAG = "AevoraUi"
    }

    private var status by mutableStateOf<Status?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) { status?.let { StatusScreen(it, ::enrol) } }
            }
        }
    }

    /** "Enter setup code": redeems the code off the main thread, then refreshes the screen and syncs. */
    private suspend fun enrol(code: String): String {
        val outcome = try {
            withContext(Dispatchers.IO) {
                val settings = Settings(KeystoreStore(this@MainActivity))
                Enroller(SyncWorker.backend(settings), settings).enrol(code, Build.MODEL)
            }
        } catch (e: StoreUnreadableException) {
            Enroller.Outcome.STORE_UNREADABLE
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // e.g. the store could not write a value. Shown instead of crashing the app.
            Log.w(TAG, "enrolment failed", e)
            return "Could not save the setup on this phone. Try again; if it keeps failing, set the phone up again."
        }
        if (outcome == Enroller.Outcome.ENROLLED) {
            SyncWorker.syncNow(this)
            refresh()
        }
        return when (outcome) {
            Enroller.Outcome.ENROLLED -> "Set up. This phone is now linked."
            Enroller.Outcome.ALREADY_ENROLLED -> "This phone is already set up."
            Enroller.Outcome.BAD_CODE -> "That code is wrong, used or expired. Ask for a new one in Aevora Parent."
            Enroller.Outcome.TRY_LATER -> "Too many tries. Wait 10 minutes and try again."
            Enroller.Outcome.OFFLINE -> "No internet. Connect and try again."
            Enroller.Outcome.SERVER_ERROR -> "The server did not answer properly. Try again later."
            Enroller.Outcome.STORE_UNREADABLE -> "Settings unreadable; this phone cannot be set up."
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
            )
        } catch (e: StoreUnreadableException) {
            base
        }
    }
}

@Composable
fun StatusScreen(s: Status, enrol: suspend (String) -> String) {
    Column(
        Modifier.padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Aevora Kids", style = MaterialTheme.typography.headlineMedium)
        Text("Device Owner: ${yesNo(s.deviceOwner)}")
        Text("Parent numbers: ${s.parentNumbers}")
        if (s.parentNumbersMissing) Text("Parent numbers not received — check Aevora Parent → Settings")
        Text("SMS command codes: ${enrolmentLabel(s.enrolment)}")
        Text("SMS commands: ${if (s.smsPermission) "ready" else "not allowed"}")
        Text("Locked: ${yesNo(s.locked)}   Bedtime: ${yesNo(s.bedtime)}")
        // Shown only until the phone is enrolled (DEVICE_SYNC.md section 1).
        if (s.enrolment == EnrolmentState.NOT_ENROLLED) SetupCodeEntry(enrol)
        HorizontalDivider()
        Text("Protections", style = MaterialTheme.typography.titleMedium)
        Text("${mark(s.uninstallBlocked)} Cannot be uninstalled")
        s.protections.forEach { (p, on) -> Text("${mark(on)} ${p.label}") }
    }
}

@Composable
private fun SetupCodeEntry(enrol: suspend (String) -> String) {
    var code by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    HorizontalDivider()
    Text("Enter setup code", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(
        value = code,
        onValueChange = { v -> code = v.filter { it.isDigit() || it == ' ' }.take(9) },
        label = { Text("8-digit code from Aevora Parent") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
    Button(
        enabled = !busy && Enroller.normaliseCode(code) != null,
        onClick = {
            busy = true
            scope.launch {
                message = enrol(code)
                busy = false
            }
        },
    ) { Text("Set up") }
    message?.let { Text(it) }
}

private fun enrolmentLabel(e: EnrolmentState) = when (e) {
    EnrolmentState.ENROLLED -> "set up"
    EnrolmentState.NOT_ENROLLED -> "not set up (not enrolled)"
    EnrolmentState.STORE_UNREADABLE -> "settings unreadable, SMS commands are ignored"
}

private fun yesNo(b: Boolean) = if (b) "Yes" else "No"

private fun mark(on: Boolean) = if (on) "[on] " else "[off]"
