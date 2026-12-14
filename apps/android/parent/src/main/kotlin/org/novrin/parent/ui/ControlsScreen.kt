package org.novrin.parent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.novrin.parent.domain.DeviceControls
import org.novrin.parent.domain.ScheduleRules

private val APP_STATE_LABEL = mapOf("on" to "On", "off" to "Off", "banned" to "Banned")

/** Phone controls (the website's /controls): choose a child, then installs, phone features and apps. Each change saves at once. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ControlsScreen(holder: ControlsScreenState, back: () -> Unit) {
    val state by holder.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var picked by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(holder) { if (state.stored == null) holder.refresh() }
    LaunchedEffect(state.message) {
        val m = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(m, withDismissAction = true, duration = SnackbarDuration.Long)
        holder.messageShown()
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(back) { Icon(Icons.Back, contentDescription = "Back") }
                Text("Phone controls", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
            PullToRefreshBox(isRefreshing = state.loading && state.stored != null, onRefresh = { holder.refresh() }, modifier = Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (state.stored == null || state.childId == null) {
                        item {
                            when {
                                state.error != null -> AppCard {
                                    Text(state.error.orEmpty())
                                    Button({ holder.refresh() }, Modifier.fillMaxWidth().height(52.dp)) { Text("Try again") }
                                }
                                state.stored != null -> AppCard { Text("Add a child first, then set their phone controls here.") }
                                else -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                            }
                        }
                        return@LazyColumn
                    }
                    if (state.children.size > 1) {
                        item {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (c in state.children) FilterChip(c.id == state.childId, { holder.selectChild(c.id) }, label = { Text(c.name) })
                            }
                        }
                    }
                    item {
                        Text(
                            "These apply to all of ${state.childName}'s phones. A phone picks up a change the next time it connects.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    item { FeaturesCard(state, holder) }
                    item {
                        AppCard {
                            Text("Apps", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Off: paused, the icon stays but it won't open. Banned: hidden, and hidden again if reinstalled. " +
                                    "\"Can't be uninstalled\" stops the app being removed.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (state.apps.none { it.installed }) {
                                Text("The phone sends its app list the next time it connects.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            AppPicker(
                                state.apps.map { it.pickerRow() }, enabled = !state.saving, onPick = { picked = it },
                                trailing = { r -> AppStateLabel(state.apps.firstOrNull { it.pkg == r.pkg }) },
                                typedTitle = "Ban an app that isn't installed", typedButton = "Ban app",
                                typedLabel = "Package name, e.g. com.zhiliaoapp.musically",
                                checkTyped = { typed ->
                                    when (val c = DeviceControls.checkBan(typed)) {
                                        is ScheduleRules.Checked.Ok -> (c.value as DeviceControls.Change.Ban).pkg to null
                                        is ScheduleRules.Checked.Errors -> null to c.errors.values.first()
                                    }
                                },
                                onTyped = { holder.ban(it) },
                            )
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    picked?.let { pkg ->
        val app = state.apps.firstOrNull { it.pkg == pkg }
        AppDialog(pkg, app, holder, state.saving) { picked = null }
    }
}

@Composable
private fun AppStateLabel(app: DeviceControls.AppRow?) {
    if (app == null) return
    Text(
        (APP_STATE_LABEL[app.state] ?: app.state) + if (app.protect) " · Can't be uninstalled" else "",
        style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
private fun FeaturesCard(state: ControlsScreenState.State, holder: ControlsScreenState) {
    val c = state.controls
    AppCard {
        Text("Installing apps", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("New apps", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((v, label) in listOf("none" to "No new apps", "store" to "Play Store only", "all" to "Play Store and app files")) {
                FilterChip(c.installs == v, { holder.setInstalls(v) }, label = { Text(label) }, enabled = !state.saving)
            }
        }
        Text("Novrin's own updates always work.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Phone features", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        for ((control, title, labels) in listOf(
            Triple("usb_file_transfer", "USB file transfer", "Allowed" to "Blocked"),
            Triple("camera", "Camera", "On" to "Off"),
            Triple("safe_browsing", "Safe browsing", "On" to "Off"),
        )) {
            Text(title, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(c.flag(control), { holder.setFlag(control, true) }, label = { Text(labels.first) }, enabled = !state.saving)
                FilterChip(!c.flag(control), { holder.setFlag(control, false) }, label = { Text(labels.second) }, enabled = !state.saving)
            }
            if (control == "safe_browsing") {
                Text(
                    "Blocks adult websites and turns on SafeSearch and YouTube Restricted Mode. If the phone loses internet after you " +
                        "turn this on, turn it off and tell us.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AppDialog(pkg: String, app: DeviceControls.AppRow?, holder: ControlsScreenState, saving: Boolean, close: () -> Unit) {
    var appState by remember(pkg) { mutableStateOf(app?.state ?: "on") }
    var protect by remember(pkg) { mutableStateOf(app?.protect ?: false) }
    var error by remember(pkg) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(app?.name ?: pkg) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(pkg + if (app?.installed == false) " (not installed)" else "", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (s in DeviceControls.APP_STATES) FilterChip(appState == s, { appState = s }, label = { Text(APP_STATE_LABEL.getValue(s)) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(protect, { protect = it })
                    Text("Can't be uninstalled")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button({
                val r = holder.setApp(pkg, appState, protect)
                error = r.errors.values.firstOrNull()
                if (error == null) close()
            }, enabled = !saving) { Text("Save") }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}
