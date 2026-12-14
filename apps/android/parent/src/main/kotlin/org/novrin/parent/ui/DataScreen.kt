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
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import org.novrin.parent.domain.DataRules

private val LIMIT_KINDS = listOf(
    "daily" to "Every day", "date" to "One date", "weekday" to "Day of the week", "weekly" to "Each week",
    "monthly" to "Each month", "window" to "Time window",
)

/** One stored limit as a line, e.g. "Every Monday: 200 MB". */
private fun limitLine(r: DataRules.Rule, labels: Map<String, String>): String {
    val mb = "${r.limitMb ?: 0} MB"
    return when (r.kind) {
        "daily" -> "Every day: $mb"
        "date" -> "On ${r.onDate}: $mb"
        "weekday" -> "Every ${r.weekday?.let { DataRules.WEEKDAYS.getOrNull(it - 1) }}: $mb"
        "weekly" -> "Each week: $mb"
        "monthly" -> "Each month: $mb"
        "window" -> "Mobile data only from ${r.timeWindow?.from} to ${r.timeWindow?.to}"
        "per_app" -> "${DataRules.appName(labels, r.app.orEmpty())}: $mb"
        else -> r.kind
    }
}

private fun used(mb: Double, limit: Int?) = DataRules.formatMb(mb) + if (limit != null) " of $limit MB" else " · no limit"

/** Data limits (the website's /data): choose a child, then mobile data usage, limits, Strict mode and per-app limits. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataScreen(holder: DataScreenState, back: () -> Unit) {
    val state by holder.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(holder) { if (state.rules == null) holder.refresh() }
    LaunchedEffect(state.message) {
        val m = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(m, withDismissAction = true, duration = SnackbarDuration.Long)
        holder.messageShown()
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(back) { Icon(Icons.Back, contentDescription = "Back") }
                Text("Data limits", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
            PullToRefreshBox(isRefreshing = state.loading && state.rules != null, onRefresh = { holder.refresh() }, modifier = Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (state.rules == null || state.childId == null) {
                        item {
                            when {
                                state.error != null -> AppCard {
                                    Text(state.error.orEmpty())
                                    Button({ holder.refresh() }, Modifier.fillMaxWidth().height(52.dp)) { Text("Try again") }
                                }
                                state.rules != null -> AppCard { Text("Add a child first, then set their data limits here.") }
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
                    item { UsageCard(state) }
                    item { LimitsCard(state, holder) }
                    item { StrictCard(state, holder) }
                    item { AppLimitsCard(state, holder) }
                    item { UsageByAppCard(state) }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun UsageCard(state: DataScreenState.State) {
    AppCard {
        Text("${state.childName}'s mobile data", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Network: ${DataRules.NETWORK_LABELS.getValue(DataScreenState.NETWORK)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Today: ${used(state.todayMb, state.dayLimit?.limitMb)}")
        Text("This month: ${used(state.monthMb, state.monthLimit)}")
    }
}

@Composable
private fun LimitsCard(state: DataScreenState.State, holder: DataScreenState) {
    var kind by rememberSaveable { mutableStateOf("daily") }
    var mb by rememberSaveable { mutableStateOf("") }
    var onDate by rememberSaveable { mutableStateOf("") }
    var weekday by rememberSaveable { mutableStateOf("") }
    var from by rememberSaveable { mutableStateOf("") }
    var to by rememberSaveable { mutableStateOf("") }
    var errors by remember { mutableStateOf(emptyMap<String, String>()) }
    AppCard {
        Text("Limits", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (state.limits.isEmpty()) Text("No limits yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (r in state.limits) RuleRow(limitLine(r.rule, state.labels), state.saving) { holder.remove(r.id) }
        HorizontalDivider()
        Text("Add or change a limit", fontWeight = FontWeight.SemiBold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((k, label) in LIMIT_KINDS) FilterChip(kind == k, { kind = k; errors = emptyMap() }, label = { Text(label) })
        }
        if (kind == "date") Field(onDate, { onDate = it }, "Date (YYYY-MM-DD)", errors["on_date"])
        if (kind == "weekday") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DataRules.WEEKDAYS.forEachIndexed { i, d -> FilterChip(weekday == "${i + 1}", { weekday = "${i + 1}" }, label = { Text(d.take(3)) }) }
            }
            errors["weekday"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        if (kind == "window") {
            Field(from, { from = it }, "From (HH:MM)", null)
            Field(to, { to = it }, "To (HH:MM)", errors["window"])
        } else {
            Field(mb, { mb = it }, "Limit in MB", errors["limit_mb"], number = true)
        }
        (errors["form"] ?: errors["network"])?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            {
                val r = holder.saveLimit(DataRules.Form(kind, limitMb = mb, onDate = onDate, weekday = weekday, from = from, to = to))
                errors = r.errors
                if (r.job != null) mb = ""
            },
            Modifier.fillMaxWidth().height(52.dp), enabled = !state.saving,
        ) { Text("Save limit") }
    }
}

@Composable
private fun StrictCard(state: DataScreenState.State, holder: DataScreenState) {
    var showSystem by rememberSaveable { mutableStateOf(false) }
    AppCard {
        Text("Strict mode", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            if (state.strictOn) "Strict mode is on: only the apps allowed below may use mobile data, within your limits."
            else "Strict mode is off: no apps are listed yet, so every app may use mobile data within your limits.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!state.hasApps) Text(NO_APPS_YET, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Show system apps", Modifier.weight(1f))
            Switch(showSystem, { showSystem = it })
        }
        for (row in DataRules.strictShown(state.allowRows, showSystem)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(row.name, fontWeight = FontWeight.SemiBold)
                    Text(row.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val allowed = row.ruleId != null
                TextButton({ holder.setAllowed(row.pkg, !allowed) }, enabled = !state.saving) {
                    Text(if (allowed) "Stop allowing" else "Allow on mobile data")
                }
            }
        }
        var typed by rememberSaveable { mutableStateOf("") }
        var error by remember { mutableStateOf<String?>(null) }
        Text("Add an app that isn't installed", fontWeight = FontWeight.SemiBold)
        Field(typed, { typed = it; error = null }, "App name, e.g. com.whatsapp", error)
        OutlinedButton(
            {
                val r = holder.setAllowed(typed, true)
                error = r.errors["app"] ?: r.errors.values.firstOrNull()
                if (r.job != null) typed = ""
            },
            Modifier.fillMaxWidth().height(52.dp), enabled = !state.saving,
        ) { Text("Allow on mobile data") }
    }
}

@Composable
private fun AppLimitsCard(state: DataScreenState.State, holder: DataScreenState) {
    var pick by rememberSaveable { mutableStateOf("") }
    var typed by rememberSaveable { mutableStateOf("") }
    var mb by rememberSaveable { mutableStateOf("") }
    var errors by remember { mutableStateOf(emptyMap<String, String>()) }
    AppCard {
        Text("Per-app limits", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (state.appLimits.isEmpty()) Text("No per-app limits yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (r in state.appLimits) RuleRow(limitLine(r.rule, state.labels), state.saving) { holder.remove(r.id) }
        HorizontalDivider()
        if (!state.hasApps) Text(NO_APPS_YET, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AppPicker(
            DataRules.pickable(state.reported, showSystem = true).map { it.pickerRow() }, enabled = !state.saving,
            onPick = { pick = it; typed = ""; errors = emptyMap() },
            typedButton = "Use this app", typedLabel = "App name, e.g. com.whatsapp",
            checkTyped = { t -> if (t.isBlank()) null to "Enter the app name, e.g. com.whatsapp." else t.trim() to null },
            onTyped = { typed = it; pick = ""; errors = emptyMap() },
        )
        val chosen = pick.ifEmpty { typed }
        Text(
            if (chosen.isEmpty()) "Choose an app above." else "App: ${DataRules.appName(state.labels, chosen)}",
            fontWeight = FontWeight.SemiBold,
        )
        errors["app"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Field(mb, { mb = it }, "Limit in MB", errors["limit_mb"], number = true)
        Button(
            {
                val r = holder.addAppLimit(pick, typed, mb)
                errors = r.errors
                if (r.job != null) { pick = ""; typed = ""; mb = "" }
            },
            Modifier.fillMaxWidth().height(52.dp), enabled = !state.saving,
        ) { Text("Save app limit") }
    }
}

@Composable
private fun UsageByAppCard(state: DataScreenState.State) {
    AppCard {
        Text("Used today, by app", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (state.usageToday.isEmpty()) Text("No mobile data used today yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (u in state.usageToday) {
            Row(Modifier.fillMaxWidth()) {
                Text(u.name, Modifier.weight(1f))
                Text(DataRules.formatMb(u.mb), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun RuleRow(line: String, saving: Boolean, onRemove: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(line, Modifier.weight(1f))
        TextButton(onRemove, enabled = !saving) { Text("Remove") }
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, error: String?, number: Boolean = false) {
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        isError = error != null, supportingText = error?.let { { Text(it) } },
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
    )
}

private const val NO_APPS_YET = "The phone sends its app list the next time it connects (on Wi-Fi). You can still type an app's name below."
