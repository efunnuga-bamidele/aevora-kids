package org.aevora.kids.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.aevora.kids.policy.AndroidDevicePolicyGateway
import org.aevora.kids.policy.PolicyManager
import org.aevora.kids.policy.Protection
import org.aevora.kids.store.EnrolmentState
import org.aevora.kids.store.KeystoreStore
import org.aevora.kids.store.Settings
import org.aevora.kids.store.StoreUnreadableException

data class Status(
    val deviceOwner: Boolean,
    val uninstallBlocked: Boolean,
    val protections: List<Pair<Protection, Boolean>>,
    val enrolment: EnrolmentState,
    val parentNumbers: Int,
    val smsPermission: Boolean,
    val locked: Boolean,
    val bedtime: Boolean,
)

// TODO(slice: study UI): this status screen becomes the parent-settings page behind the PIN / offline code.
class MainActivity : ComponentActivity() {
    private var status by mutableStateOf<Status?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) { status?.let { StatusScreen(it) } }
            }
        }
    }

    override fun onResume() {
        super.onResume()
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
            smsPermission = checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED,
            locked = false,
            bedtime = false,
        )
        status = try {
            base.copy(
                enrolment = settings.enrolmentState,
                parentNumbers = settings.parentNumbers.size,
                locked = settings.locked,
                bedtime = settings.bedtime,
            )
        } catch (e: StoreUnreadableException) {
            base
        }
    }
}

@Composable
fun StatusScreen(s: Status) {
    Column(
        Modifier.padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("Aevora Kids", style = MaterialTheme.typography.headlineMedium)
        Text("Device Owner: ${yesNo(s.deviceOwner)}")
        Text("Parent numbers: ${s.parentNumbers}")
        Text("SMS command codes: ${enrolmentLabel(s.enrolment)}")
        Text("SMS commands: ${if (s.smsPermission) "ready" else "not allowed"}")
        Text("Locked: ${yesNo(s.locked)}   Bedtime: ${yesNo(s.bedtime)}")
        HorizontalDivider()
        Text("Protections", style = MaterialTheme.typography.titleMedium)
        Text("${mark(s.uninstallBlocked)} Cannot be uninstalled")
        s.protections.forEach { (p, on) -> Text("${mark(on)} ${p.label}") }
    }
}

private fun enrolmentLabel(e: EnrolmentState) = when (e) {
    EnrolmentState.ENROLLED -> "set up"
    EnrolmentState.NOT_ENROLLED -> "not set up (not enrolled)"
    EnrolmentState.STORE_UNREADABLE -> "settings unreadable, SMS commands are ignored"
}

private fun yesNo(b: Boolean) = if (b) "Yes" else "No"

private fun mark(on: Boolean) = if (on) "[on] " else "[off]"
