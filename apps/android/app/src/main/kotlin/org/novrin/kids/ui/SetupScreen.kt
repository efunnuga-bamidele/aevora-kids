package org.novrin.kids.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import org.novrin.kids.R
import org.novrin.kids.setup.Checklist
import org.novrin.kids.setup.Step
import org.novrin.kids.setup.StepId
import org.novrin.kids.setup.StepStatus
import org.novrin.kids.setup.accountLabel

/** System pages the checklist's buttons open. */
enum class SettingsPage { ABOUT_PHONE, DEVELOPER_OPTIONS, ACCOUNTS, USERS }

/** What the setup checklist screen can do; each suspend call returns the re-evaluated checklist. */
class SetupActions(
    val refresh: suspend () -> Checklist,
    val pair: suspend (String) -> Checklist,
    /** Shows the pairing-code box in the notifications; returns the words to show under the button. */
    val pairInNotification: suspend () -> String,
    val makeManager: suspend () -> Checklist,
    val setXiaomiDone: suspend (Boolean) -> Checklist,
    val finishRestore: suspend () -> Checklist,
    val open: (SettingsPage) -> Unit,
    val addAccount: (String) -> Unit,
    val enrol: suspend (String) -> SetupResult,
    val back: () -> Unit,
)

/** Title, short explanation and button label of each step. */
internal object SetupWords {
    fun title(id: StepId) = when (id) {
        StepId.ANDROID_VERSION -> "Android 11 or newer"
        StepId.XIAOMI -> "Xiaomi: two switches first"
        StepId.DEVELOPER_OPTIONS -> "Turn on Developer options"
        StepId.WIRELESS_DEBUGGING -> "Connect Wireless debugging"
        StepId.ACCOUNTS -> "Sign out of every account"
        StepId.ONE_USER -> "Only one user"
        StepId.MAKE_MANAGER -> "Make Novrin the phone manager"
        StepId.SIGN_BACK_IN -> "Sign accounts back in"
        StepId.LINK_PARENT -> "Link to Novrin Parent"
    }

    fun detail(id: StepId) = when (id) {
        StepId.ANDROID_VERSION -> "Setting up on the phone needs Android 11 or newer."
        StepId.XIAOMI -> "Do this while your Mi account is still signed in. In Developer options, turn on " +
            "\"Install via USB\" and \"USB debugging (Security settings)\". Xiaomi asks for the Mi account and a SIM " +
            "card. No Developer options yet? Do the next step first, then come back."
        StepId.DEVELOPER_OPTIONS -> "Open About phone and tap Build number 7 times quickly (Xiaomi: MIUI version or " +
            "OS version). Type your screen lock if asked."
        StepId.WIRELESS_DEBUGGING -> "The phone must be on Wi-Fi. Tap Show code box, open Wireless debugging (in " +
            "Developer options) and turn it on, tap \"Pair device with pairing code\", then pull down the " +
            "notifications and type the 6 numbers there."
        StepId.ACCOUNTS -> "For a few minutes the phone must have no accounts. Signing out does not delete apps, " +
            "photos or chats, but back up WhatsApp first (WhatsApp, Settings, Chats, Chat backup). Novrin remembers " +
            "this list so you can sign back in afterwards."
        StepId.ONE_USER -> "Remove guests, other users and Second space, and turn off Dual apps."
        StepId.MAKE_MANAGER -> "When every step above is ticked, tap the button."
        StepId.SIGN_BACK_IN -> "Sign these back in within the hour: WhatsApp and Telegram inside their apps, the " +
            "others here."
        StepId.LINK_PARENT -> "In Novrin Parent, make a setup code and type its 8 numbers here."
    }
}

@Composable
fun SetupScreen(a: SetupActions, resumes: Int) {
    var list by remember { mutableStateOf<Checklist?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val act: (suspend () -> Checklist) -> Unit = { block ->
        if (!busy) {
            busy = true
            scope.launch {
                list = block()
                busy = false
            }
        }
    }
    // Every return to the app (for example from Settings) checks everything again.
    LaunchedEffect(resumes) { act(a.refresh) }
    BackHandler(onBack = a.back)

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            TextButton(onClick = a.back) { Text("Back") }
            Text(
                "Set up this phone",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "Do the steps in order. Come back here after each one.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = { act(a.refresh) },
                enabled = !busy,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(24.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 3.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Checking...")
                } else {
                    Text("Refresh")
                }
            }
            val l = list ?: return@Column
            l.steps.forEachIndexed { i, step ->
                StepCard(i + 1, step, l) { StepBody(step, l, busy, act, a) }
            }
        }
    }
}

@Composable
private fun StepBody(step: Step, l: Checklist, busy: Boolean, act: (suspend () -> Checklist) -> Unit, a: SetupActions) {
    val todo = step.status == StepStatus.TODO
    when (step.id) {
        StepId.ANDROID_VERSION -> Unit
        StepId.XIAOMI -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = step.status == StepStatus.DONE,
                    onCheckedChange = { checked -> act { a.setXiaomiDone(checked) } },
                    enabled = !busy && step.status != StepStatus.BLOCKED,
                )
                Text("I have turned both on", style = MaterialTheme.typography.bodyLarge)
            }
            if (todo) ActionButton("Open Developer options") { a.open(SettingsPage.DEVELOPER_OPTIONS) }
        }
        StepId.DEVELOPER_OPTIONS -> if (todo) ActionButton("Open About phone") { a.open(SettingsPage.ABOUT_PHONE) }
        StepId.WIRELESS_DEBUGGING -> if (todo) PairEntry(busy, act, a)
        StepId.ACCOUNTS -> if (step.status != StepStatus.BLOCKED) {
            for (acc in l.accounts) {
                AccountRow(accountLabel(acc.type), acc.name, back = null) {
                    OutlinedButton(onClick = { a.open(SettingsPage.ACCOUNTS) }) { Text("Open") }
                }
            }
            if (todo) ActionButton("Check again", enabled = !busy) { act(a.refresh) }
        }
        StepId.ONE_USER -> if (todo) ActionButton("Open Users") { a.open(SettingsPage.USERS) }
        StepId.MAKE_MANAGER -> if (step.status != StepStatus.DONE) {
            Button(
                onClick = { act(a.makeManager) },
                enabled = !busy && l.managerEnabled,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
            ) { Text("Make Novrin the phone manager") }
        }
        StepId.SIGN_BACK_IN -> if (step.status != StepStatus.BLOCKED) {
            for (r in l.restore) {
                AccountRow(accountLabel(r.account.type), r.account.name, back = r.back) {
                    if (!r.back) OutlinedButton(onClick = { a.addAccount(r.account.type) }) { Text("Sign in") }
                }
            }
            if (todo) {
                ActionButton("Check again", enabled = !busy) { act(a.refresh) }
                TextButton(onClick = { act(a.finishRestore) }, enabled = !busy) { Text("I'm finished signing in") }
            }
        }
        StepId.LINK_PARENT -> if (todo) SetupCodeEntry(a.enrol)
    }
    l.message?.takeIf { it.step == step.id }?.let {
        Text(it.text, style = MaterialTheme.typography.bodyLarge, color = if (it.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun StepCard(number: Int, step: Step, l: Checklist, body: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    val next = step.status == StepStatus.TODO && l.steps.firstOrNull { it.status == StepStatus.TODO }?.id == step.id
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = if (next) c.secondaryContainer else c.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(number, step.status)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(SetupWords.title(step.id), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                    Text(
                        step.reason,
                        style = MaterialTheme.typography.bodyMedium,
                        color = when (step.status) {
                            StepStatus.DONE -> c.primary
                            StepStatus.TODO -> c.onSurface
                            StepStatus.BLOCKED -> c.onSurfaceVariant
                        },
                    )
                }
            }
            if (step.status != StepStatus.DONE) {
                Text(SetupWords.detail(step.id), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            }
            body()
        }
    }
}

@Composable
private fun StatusBadge(number: Int, status: StepStatus) {
    val c = MaterialTheme.colorScheme
    val (bg, fg) = when (status) {
        StepStatus.DONE -> c.primary to c.onPrimary
        StepStatus.TODO -> c.secondary to c.onSecondary
        StepStatus.BLOCKED -> c.surfaceVariant to c.onSurfaceVariant
    }
    Box(Modifier.size(36.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
        when (status) {
            StepStatus.DONE -> Icon(painterResource(R.drawable.ic_check), contentDescription = "Done", tint = fg, modifier = Modifier.size(22.dp))
            StepStatus.BLOCKED -> Icon(painterResource(R.drawable.ic_lock), contentDescription = "Not yet", tint = fg, modifier = Modifier.size(20.dp))
            StepStatus.TODO -> Text(number.toString(), style = MaterialTheme.typography.labelLarge, color = fg)
        }
    }
}

@Composable
private fun ActionButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Text(label)
    }
}

/** One account: its kind and name, a tick when [back] is true (null: no tick shown), and a button. */
@Composable
private fun AccountRow(label: String, name: String, back: Boolean?, button: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) {
            Icon(
                painterResource(if (back) R.drawable.ic_check else R.drawable.ic_close),
                contentDescription = if (back) "Signed in" else "Not yet",
                tint = if (back) c.primary else c.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(name, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
        }
        button()
    }
}

@Composable
private fun PairEntry(busy: Boolean, act: (suspend () -> Checklist) -> Unit, a: SetupActions) {
    var code by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    // The pairing dialog closes on many phones when Settings leaves the screen, so the code goes in the notification.
    Button(
        onClick = { scope.launch { notice = a.pairInNotification() } },
        enabled = !busy,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) { Text("Show code box in notifications") }
    notice?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
    ActionButton("Open Developer options") { a.open(SettingsPage.DEVELOPER_OPTIONS) }
    Text("Or type it here", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
    OutlinedTextField(
        value = code,
        onValueChange = { v -> code = v.filter { it in '0'..'9' }.take(PAIR_CODE_LENGTH) },
        label = { Text("Pairing code (6 numbers)") },
        singleLine = true,
        enabled = !busy,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedButton(
        onClick = { act { a.pair(code) } },
        enabled = !busy && code.length == PAIR_CODE_LENGTH,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
    ) { Text("Pair") }
}

private const val PAIR_CODE_LENGTH = 6
