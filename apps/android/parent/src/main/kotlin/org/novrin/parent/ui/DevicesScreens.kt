package org.novrin.parent.ui

import android.content.ActivityNotFoundException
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
fun DevicesScreen(holder: DevicesListState, open: (String) -> Unit) {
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
                            DeviceListLine(d) { open(d.id) }
                        }
                    }
                }
            }
        }
    }
    val list = state.list
    if (state.addOpen && list != null) AddDeviceDialog(list.children, state.adding, state.addError, holder::closeAdd, holder::addDevice)
}

@Composable
private fun DeviceListLine(d: DeviceLineUi, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Device, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text(d.title, fontWeight = FontWeight.SemiBold)
                Text(d.detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            StatusChip(d.health)
            Icon(Icons.Chevron, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        d.warning?.let { NoteBox(it, Devices.Tone.WARN) }
    }
}

@Composable
private fun AddDeviceDialog(
    children: List<ChildNameRow>,
    adding: Boolean,
    error: String?,
    dismiss: () -> Unit,
    add: (String?, String) -> Unit,
) {
    var childId by rememberSaveable { mutableStateOf(children.singleOrNull()?.id) }
    var platform by rememberSaveable { mutableStateOf("android") }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Add a device") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Whose device is it?", fontWeight = FontWeight.SemiBold)
                children.forEach { c -> Choice(c.name, childId == c.id) { childId = c.id } }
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
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { holder.autoRefresh() }
    }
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
                    item { UpdatedLine(d.fetchedAtMs, d.fromCache || state.error != null, now) }
                    item { DeviceHeader(d, now) }
                    val busy = state.sending != null
                    if (d.controllable) item { ControlsCard(d, busy, holder::request) }
                    if (d.controllable && d.device.platform == "android") item { LocateCard(d, busy, now, holder::request) }
                    if (d.controllable && d.device.platform == "android" && d.device.ownerStatus == "active") {
                        item { SetupModeCard(busy, holder::request) }
                        item { ReleaseCard(busy, holder::request) }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    state.confirming?.confirm?.let { c ->
        AlertDialog(
            onDismissRequest = holder::cancel,
            title = { Text(c.title) },
            text = { Text(c.text) },
            confirmButton = {
                Button(
                    { holder.confirm() },
                    colors = if (c.danger) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                    else ButtonDefaults.buttonColors(),
                ) { Text(c.yes) }
            },
            dismissButton = { TextButton(holder::cancel) { Text(c.no) } },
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
        if (d.device.ownerStatus == "pending") Text("This device has not been set up yet.")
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
