package org.novrin.parent.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import org.novrin.parent.Links
import org.novrin.parent.data.ChildNameRow
import org.novrin.parent.data.DeviceDetail
import org.novrin.parent.domain.DeviceCommands
import org.novrin.parent.domain.Devices

/** The current time, ticking every [periodMs], for "5 min ago" wording. */
@Composable
internal fun rememberNow(periodMs: Long = 30_000): Long {
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(periodMs)
            value = System.currentTimeMillis()
        }
    }
    return now
}

@Composable
private fun UpdatedLine(fetchedAtMs: Long, offline: Boolean, now: Long) {
    Text(
        "Updated ${Devices.ago(fetchedAtMs, now)}" + if (offline) " · offline" else "",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun StatusChip(health: Devices.Health) {
    val (fg, bg) = toneColors(health.tone)
    Text(
        health.label, color = fg, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

@Composable
private fun NoteBox(text: String, tone: Devices.Tone) {
    val (fg, bg) = toneColors(tone)
    Text(text, color = fg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bg).padding(8.dp))
}

@Composable
private fun LoadingOrError(loading: Boolean, error: String?, retry: () -> Unit) {
    if (loading || error == null) {
        Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    } else {
        AppCard {
            Text(error)
            Button(retry, Modifier.fillMaxWidth().height(52.dp)) { Text("Try again") }
        }
    }
}

/** The Devices tab: each child with their devices, and "Add a device". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DevicesScreen(
    holder: DevicesListState,
    open: (String) -> Unit,
    closeAdd: () -> Unit = holder::closeAdd,
    openStep: (String, PendingStep) -> Unit = { id, _ -> open(id) },
) {
    val state by holder.state.collectAsState()
    val now = rememberNow()
    val context = LocalContext.current
    LaunchedEffect(holder) { holder.refresh() }
    PullToRefreshBox(isRefreshing = state.loading && state.list != null, onRefresh = { holder.refresh() }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { Text("Devices", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }
            val list = state.list
            if (list == null) {
                item { LoadingOrError(state.loading, state.error) { holder.refresh() } }
                return@LazyColumn
            }
            item { UpdatedLine(list.fetchedAtMs, list.fromCache || state.error != null, now) }
            if (list.children.isEmpty()) {
                item {
                    AppCard {
                        Text("Add a child first", fontWeight = FontWeight.SemiBold)
                        Text("Then you can add their devices.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button({ openInBrowser(context, "https://${Links.SITE_HOST}/children/new") }, Modifier.fillMaxWidth().height(52.dp)) {
                            Text("Add a child on the website")
                        }
                    }
                }
                return@LazyColumn
            }
            item { Button({ holder.openAdd() }, Modifier.fillMaxWidth().height(52.dp)) { Text("Add a device") } }
            items(groupDevices(list, now), key = { it.childId }) { group ->
                AppCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                            Text(group.name.trim().take(1).uppercase(), color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
                        }
                        Text(group.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    }
                    if (group.devices.isEmpty()) {
                        Text("No devices yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        group.devices.forEachIndexed { i, d ->
                            if (i > 0) HorizontalDivider()
                            DeviceListLine(d, { open(d.id) }, { openStep(d.id, it) })
                        }
                    }
                }
            }
        }
    }
    val list = state.list
    if (state.addOpen && list != null) AddDeviceDialog(list.children, state.addChildId, state.adding, state.addError, closeAdd, holder::addDevice)
}

@Composable
private fun DeviceListLine(d: DeviceLineUi, onClick: () -> Unit, onStep: (PendingStep) -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Device, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(d.title, fontWeight = FontWeight.SemiBold)
                Text(d.detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!d.pending) StatusChip(d.health)  // a waiting device's line already says so
            Icon(Icons.Chevron, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        d.warning?.let { NoteBox(it, Devices.Tone.WARN) }
        if (d.pending) PendingButtons({ onStep(PendingStep.NEW_CODE) }, { onStep(PendingStep.CANCEL) })
    }
}

/** A waiting device's two actions, in a list: each opens the device's page, which then gets the code or asks before cancelling. */
@Composable
internal fun PendingButtons(newCode: () -> Unit, cancel: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(newCode, Modifier.weight(1f)) { Text(GET_NEW_CODE) }
        OutlinedButton(
            cancel, Modifier.weight(1f),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) { Text(CANCEL_DEVICE) }
    }
}

internal const val GET_NEW_CODE = "Get a new code"
internal const val CANCEL_DEVICE = "Cancel"

@Composable
private fun AddDeviceDialog(
    children: List<ChildNameRow>,
    preselected: String?,
    adding: Boolean,
    error: String?,
    dismiss: () -> Unit,
    add: (String?, String) -> Unit,
) {
    // The parent's own tap wins; until then the child follows the list, so a preselected child that loads late gets chosen.
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val childId = picked?.takeIf { p -> children.any { it.id == p } } ?: initialAddChild(preselected, children.map { it.id })
    var platform by rememberSaveable { mutableStateOf("android") }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Add a device") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Whose device is it?", fontWeight = FontWeight.SemiBold)
                children.forEach { c -> Choice(c.name, childId == c.id) { picked = c.id } }
                Text("Type of device", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                Choice("Android phone or tablet", platform == "android") { platform = "android" }
                Choice("Windows laptop or PC", platform == "windows") { platform = "windows" }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { Button({ add(childId, platform) }, enabled = !adding) { Text(if (adding) "Creating code…" else "Get set-up code") } },
        dismissButton = { TextButton(dismiss, enabled = !adding) { Text("Cancel") } },
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}

/** One device's page: its status, the controls, Locate, setup mode and Remove Novrin. Re-reads itself while shown. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeviceScreen(holder: DeviceScreenState, back: () -> Unit) {
    val state by holder.state.collectAsState()
    val now = rememberNow()
    val snackbar = remember { SnackbarHostState() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(holder) {
        if (state.detail == null) holder.refresh()
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                holder.autoRefresh()
            } finally {
                holder.leave()  // the offline code never outlives the page being on screen
            }
        }
    }
    DisposableEffect(holder) { onDispose { holder.leave() } }
    LaunchedEffect(state.message) {
        val m = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(m, withDismissAction = true, duration = SnackbarDuration.Long)
        holder.messageShown()
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(back) { Icon(Icons.Back, contentDescription = "Back") }
                Text(state.detail?.name?.replaceFirstChar { it.uppercase() } ?: "Device", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
            PullToRefreshBox(isRefreshing = state.loading && state.detail != null, onRefresh = { holder.refresh() }, modifier = Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    val d = state.detail
                    if (state.gone) {
                        item {
                            AppCard {
                                Text("This device is no longer in your family.")
                                Button(back, Modifier.fillMaxWidth().height(52.dp)) { Text("Back to devices") }
                            }
                        }
                        return@LazyColumn
                    }
                    if (d == null) {
                        item { LoadingOrError(state.loading, state.error) { holder.refresh() } }
                        return@LazyColumn
                    }
                    if (d.device.ownerStatus == "pending" || (state.code != null && d.device.ownerStatus == "active")) item { SetupCodeCard(state, holder, d.device.ownerStatus) }
                    item { UpdatedLine(d.fetchedAtMs, d.fromCache || state.error != null, now) }
                    item { DeviceHeader(d, now) }
                    val busy = state.sending != null
                    if (d.controllable) item { ControlsCard(d, busy, holder::request) }
                    if (d.controllable && d.device.platform == "android") item { LocateCard(d, busy, now, holder::request) }
                    if (d.device.ownerStatus != "pending") {
                        item {
                            Column {
                                Text("Manage device", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                                Text("For setting it up, or when it is offline, lost or replaced.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (d.controllable && d.device.platform == "android" && d.device.ownerStatus == "active") item { SetupModeCard(busy, holder::request) }
                        if (d.controllable) {
                            item { OfflineCodeCard(state.offline, holder) }
                            item { SmsCard(state, holder) }
                        }
                        item { LostCard(d.device.ownerStatus, state.ownerBusy, holder::ask) }
                        if (d.controllable && d.device.platform == "android" && d.device.ownerStatus == "active") item { ReleaseCard(busy, holder::request) }
                    }
                    item { HistoryCard(commandHistory(d.commands, now)) }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    (state.confirming?.confirm ?: state.asking?.confirm)?.let { c ->
        val cancel = { holder.cancel(); holder.cancelAsk() }
        AlertDialog(
            onDismissRequest = cancel,
            title = { Text(c.title) },
            text = { Text(c.text) },
            confirmButton = {
                Button(
                    { if (state.asking != null) holder.confirmOwner() else holder.confirm() },
                    colors = if (c.danger) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                    else ButtonDefaults.buttonColors(),
                ) { Text(c.yes) }
            },
            dismissButton = { TextButton(cancel) { Text(c.no) } },
        )
    }
}

@Composable
private fun DeviceHeader(d: DeviceDetail, now: Long) {
    val health = Devices.health(d.device.ownerStatus, d.device.lastSeen, d.released, now)
    AppCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Device, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(Devices.PLATFORM_LABELS[d.device.platform] ?: d.device.platform, fontWeight = FontWeight.SemiBold)
                d.device.model?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            StatusChip(health)
        }
        Text("Last seen ${Devices.relativeTime(d.device.lastSeen, now)}" + (d.device.battery?.let { " · battery $it%" } ?: ""))
        Devices.protectionNote(d.device.ownerStatus, d.device.protected, d.released)?.let { NoteBox(it.text, if (it.ok) Devices.Tone.OK else Devices.Tone.WARN) }
        if (d.released) {
            NoteBox("Novrin was removed from this phone. You can uninstall Novrin Kids from the phone's Settings, then remove the device.", Devices.Tone.MUTED)
        }
        if (d.device.ownerStatus == "pending") Text("$WAITING_LINE.")
    }
}

@Composable
private fun Section(title: String) = Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

@Composable
private fun ControlsCard(d: DeviceDetail, busy: Boolean, send: (DeviceAction) -> Unit) {
    var minutes by rememberSaveable { mutableStateOf("30") }
    var mb by rememberSaveable { mutableStateOf("100") }
    AppCard {
        Text("Controls", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Section("Lock & unlock")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ send(DeviceActions.lock(d.name)) }, Modifier.weight(1f), enabled = !busy) { Text("Lock") }
            OutlinedButton({ send(DeviceActions.unlock) }, Modifier.weight(1f), enabled = !busy) { Text("Unlock") }
        }
        OutlinedButton({ send(DeviceActions.applyRules) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("Refresh rules") }
        Section("Bedtime")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ send(DeviceActions.bedtime(true)) }, Modifier.weight(1f), enabled = !busy) { Text("Bedtime on") }
            OutlinedButton({ send(DeviceActions.bedtime(false)) }, Modifier.weight(1f), enabled = !busy) { Text("Bedtime off") }
        }
        Section("Extra time")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField(minutes, { minutes = it }, "Minutes", Modifier.weight(1f))
            Button({ send(DeviceActions.bonus(minutes)) }, enabled = !busy) { Text("Give bonus") }
        }
        Section("Data")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ send(DeviceActions.data("on")) }, Modifier.weight(1f), enabled = !busy) { Text("Data on") }
            OutlinedButton({ send(DeviceActions.data("off")) }, Modifier.weight(1f), enabled = !busy) { Text("Data off") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField(mb, { mb = it }, "MB", Modifier.weight(1f))
            Button({ send(DeviceActions.addData(mb)) }, enabled = !busy) { Text("Add data") }
        }
    }
}

@Composable
private fun NumberField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier) {
    OutlinedTextField(
        value, { onChange(it.filter(Char::isDigit).take(4)) }, modifier, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

@Composable
private fun LocateCard(d: DeviceDetail, busy: Boolean, now: Long, send: (DeviceAction) -> Unit) {
    val context = LocalContext.current
    AppCard {
        Text("Where is it?", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text("Location is only taken when you tap Locate. The phone must be online to answer.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        d.location?.let { loc ->
            Text(DeviceCommands.locationText(loc.at, loc.accuracyM, now) + ".")
            TextButton({
                val url = DeviceCommands.mapUrl(loc.lat, loc.lng)
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: ActivityNotFoundException) {
                    openInBrowser(context, url)
                }
            }) { Text("Open map") }
        }
        OutlinedButton({ send(DeviceActions.locate) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("Locate") }
    }
}

@Composable
private fun SetupModeCard(busy: Boolean, send: (DeviceAction) -> Unit) {
    AppCard {
        Text("Setup mode", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(
            "Lets this phone add accounts (Google, Mi) and use USB debugging. Turns itself off after the time you choose.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ send(DeviceActions.setupMode(60)) }, Modifier.weight(1f), enabled = !busy) { Text("Allow for 1 hour") }
            OutlinedButton({ send(DeviceActions.setupMode(0)) }, Modifier.weight(1f), enabled = !busy) { Text("End setup mode") }
        }
    }
}

@Composable
private fun ReleaseCard(busy: Boolean, send: (DeviceAction) -> Unit) {
    AppCard {
        Text(DeviceActions.RELEASE_TITLE, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(DeviceActions.RELEASE_TEXT, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(
            { send(DeviceActions.release) }, Modifier.fillMaxWidth(), enabled = !busy,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) { Text(DeviceActions.RELEASE_TITLE) }
    }
}

@Composable
private fun CardTitle(text: String) = Text(text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)

/**
 * A device added but not set up: its set-up code, when it stops working, what to do on the child's device (for a laptop,
 * the installer line with a Copy button), Get a new code and Cancel. Once the device uses the code (the page re-reads
 * itself every 30 s), the card says it is linked.
 */
@Composable
private fun SetupCodeCard(state: DeviceScreenState.State, holder: DeviceScreenState, ownerStatus: String) {
    val now = rememberNow(1_000)
    val context = LocalContext.current
    val code = state.code
    val ui = code?.let { setupCode(it, now, ownerStatus) }
    AppCard {
        if (code != null && ui != null && ui.linked) {
            CardTitle(LINKED_TITLE)
            Text("It now shows in the list and follows the rules you set. You don't need this code any more.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(holder::hideCode, Modifier.fillMaxWidth().height(52.dp)) { Text("OK") }
            return@AppCard
        }
        if (ownerStatus != "pending") return@AppCard
        if (code == null || ui == null) {
            CardTitle("Set-up code")
            Text("Get a code to set this device up. Each code works once, for 30 minutes.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            CardTitle("Set-up code" + (code.childName?.let { " for $it" } ?: ""))
            Text(ui.code, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
            Text(ui.line, color = if (ui.expired) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            if (!ui.expired) {
                Text(setupSteps(code))
                if (code.platform == "windows") {
                    val line = windowsInstallLine(code)
                    Text(
                        line, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(8.dp),
                    )
                    OutlinedButton({
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Novrin set-up line", line))
                        holder.say("Copied. Paste it into PowerShell on the laptop.")
                    }, Modifier.fillMaxWidth()) { Text("Copy") }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ holder.newCode() }, Modifier.weight(1f), enabled = !state.codeBusy) { Text(if (state.codeBusy) "Creating code…" else GET_NEW_CODE) }
            if (ui?.expired == false) OutlinedButton(holder::hideCode, Modifier.weight(1f)) { Text("Hide code") }
        }
        OutlinedButton(
            { holder.ask(OwnerAction.DELETE_PENDING) }, Modifier.fillMaxWidth(), enabled = !state.ownerBusy,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) { Text(CANCEL_DEVICE) }
    }
}

/** The offline unlock code: shown on request, new every 30 seconds, hidden when the page is left. */
@Composable
private fun OfflineCodeCard(offline: OfflineCodeUi?, holder: DeviceScreenState) {
    AppCard {
        CardTitle("Offline unlock code")
        Text("Type this on the device's lock screen when it cannot reach the internet. It changes every 30 seconds.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (offline == null) {
            OutlinedButton({ holder.showOfflineCode() }, Modifier.fillMaxWidth()) { Text("Show offline code") }
            return@AppCard
        }
        if (offline.error != null) {
            Text(offline.error, color = MaterialTheme.colorScheme.error)
        } else {
            val now = rememberNow(1_000)
            val secs = offline.untilMs?.let { maxOf(0L, (it - now + 999) / 1000) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(offline.code ?: "……", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                if (secs != null) CircularProgressIndicator(progress = { secs / 30f }, modifier = Modifier.size(28.dp))
            }
            if (secs != null) Text("New code in $secs s", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(holder::hideOfflineCode, Modifier.fillMaxWidth()) { Text("Hide code") }
    }
}

/** The SMS code: pick a command, get the exact text, then open the SMS app with it or copy it. */
@Composable
private fun SmsCard(state: DeviceScreenState.State, holder: DeviceScreenState) {
    val context = LocalContext.current
    var choice by rememberSaveable { mutableStateOf("LOCK") }
    var amount by rememberSaveable { mutableStateOf("") }
    AppCard {
        CardTitle("SMS code")
        Text("No internet on the device? Send this text message to its SIM from your registered number. Each code works once.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        DeviceCommands.SMS_CHOICES.forEach { (key, label) -> Choice(label, choice == key) { choice = key } }
        if (choice == "BONUS" || choice == "DATA_ADD") {
            NumberField(amount, { amount = it }, if (choice == "BONUS") "Minutes (1–240)" else "MB (1–2048)", Modifier.fillMaxWidth())
        }
        Button({ holder.makeSms(choice, amount) }, Modifier.fillMaxWidth(), enabled = !state.smsBusy) { Text(if (state.smsBusy) "Making code…" else "Get SMS code") }
        state.sms?.let { text ->
            Text("Send exactly:", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    val sms = smsIntent(null, text)  // the device's SIM number is not stored, so the parent picks the contact
                    try {
                        context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(sms.uri)).putExtra("sms_body", sms.body))
                    } catch (_: ActivityNotFoundException) {
                        holder.say("No SMS app found. Copy the text instead.")
                    }
                }, Modifier.weight(1f)) { Text("Open SMS app") }
                OutlinedButton({
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SMS code", text))
                    holder.say("Copied.")
                }, Modifier.weight(1f)) { Text("Copy") }
            }
        }
    }
}

/** "Lost or replaced?": Mark lost, Retire and Remove device, each asked first. */
@Composable
private fun LostCard(status: String, busy: Boolean, ask: (OwnerAction) -> Unit) {
    AppCard {
        CardTitle("Lost or replaced?")
        if (status != "retired") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (status != "lost") OutlinedButton({ ask(OwnerAction.LOST) }, Modifier.weight(1f), enabled = !busy) { Text("Mark lost") }
                OutlinedButton(
                    { ask(OwnerAction.RETIRE) }, Modifier.weight(1f), enabled = !busy,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Retire") }
            }
        }
        Section("Remove device")
        Text("Takes it off your family. It stops syncing and can't be controlled from here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(
            { ask(OwnerAction.REMOVE) }, Modifier.fillMaxWidth(), enabled = !busy,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) { Text("Remove device") }
    }
}

/** The commands sent to this device, latest first. */
@Composable
private fun HistoryCard(lines: List<HistoryLineUi>) {
    AppCard {
        CardTitle("Command history")
        if (lines.isEmpty()) Text("No commands sent yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        lines.forEachIndexed { i, line ->
            if (i > 0) HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(line.label)
                    Text(line.time, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                StatusChip(line.status)
            }
        }
    }
}
