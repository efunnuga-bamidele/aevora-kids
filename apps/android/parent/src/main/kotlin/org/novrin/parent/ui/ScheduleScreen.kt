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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.novrin.parent.domain.ScheduleRules

/** The slot being added (old = null) or edited in the slot dialog. */
private data class SlotDraft(val old: ScheduleRules.Slot?, val kind: String, val days: Set<Int>, val from: String, val to: String)

/** Schedule and apps: choose a child, their time slots, app categories and fun time. Every save goes to the child's phones. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleScreen(holder: ScheduleScreenState, back: () -> Unit) {
    val state by holder.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    var draft by remember { mutableStateOf<SlotDraft?>(null) }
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
                Text("Schedule and apps", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
            PullToRefreshBox(isRefreshing = state.loading && state.stored != null, onRefresh = { holder.refresh() }, modifier = Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (state.stored == null) {
                        item {
                            if (state.error == null) {
                                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                            } else {
                                AppCard {
                                    Text(state.error.orEmpty())
                                    Button({ holder.refresh() }, Modifier.fillMaxWidth().height(52.dp)) { Text("Try again") }
                                }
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
                    item { SlotsCard(state, holder) { draft = it } }
                    item {
                        AppCard {
                            Text("Apps", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("Tap an app to set it as Study, Fun, Blocked or Always allowed. Apps are Fun unless you choose.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            AppPicker(state.apps, enabled = !state.saving, onPick = { picked = it }, trailing = { a ->
                                Text(ScheduleLabels.CATEGORIES[a.category] ?: a.category, style = MaterialTheme.typography.labelLarge)
                            })
                        }
                    }
                    item { CapsCard(state, holder) }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    draft?.let { SlotDialog(it, holder, state.saving) { draft = null } }
    picked?.let { pkg ->
        val current = state.categories[pkg] ?: "fun"
        var error by remember(pkg) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { picked = null },
            title = { Text(state.apps.firstOrNull { it.pkg == pkg }?.name ?: pkg) },
            text = {
                Column {
                    for ((cat, label) in ScheduleLabels.CATEGORIES) {
                        TextButton({
                            val r = holder.setCategory(pkg, cat)
                            error = r.errors.values.firstOrNull()
                            if (error == null) picked = null
                        }, enabled = !state.saving) {
                            Text(if (cat == current) "$label (now)" else label)
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton({ picked = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SlotsCard(state: ScheduleScreenState.State, holder: ScheduleScreenState, edit: (SlotDraft) -> Unit) {
    AppCard {
        Text("Time slots", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (state.slots.isEmpty()) Text("No time slots yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.slots.forEachIndexed { i, s ->
            if (i > 0) HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(ScheduleLabels.KINDS[s.kind] ?: s.kind, fontWeight = FontWeight.SemiBold)
                    Text(ScheduleLabels.slotLine(s), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton({ edit(SlotDraft(s, s.kind, s.days.toSet(), s.from, s.to)) }, enabled = !state.saving) { Text("Edit") }
                TextButton({ holder.deleteSlot(s) }, enabled = !state.saving) { Text("Delete") }
            }
        }
        OutlinedButton({ edit(SlotDraft(null, "bedtime", (1..7).toSet(), "21:00", "06:00")) }, Modifier.fillMaxWidth().height(52.dp), enabled = !state.saving) {
            Text("Add a time slot")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SlotDialog(start: SlotDraft, holder: ScheduleScreenState, saving: Boolean, close: () -> Unit) {
    var d by remember(start) { mutableStateOf(start) }
    var errors by remember(start) { mutableStateOf(emptyMap<String, String>()) }
    var picking by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (start.old == null) "Add a time slot" else "Edit time slot") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((k, label) in ScheduleLabels.KINDS) FilterChip(d.kind == k, { d = d.copy(kind = k) }, label = { Text(label) })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    ScheduleLabels.DAYS.forEachIndexed { i, label ->
                        val day = i + 1
                        FilterChip(day in d.days, { d = d.copy(days = if (day in d.days) d.days - day else d.days + day) }, label = { Text(label) })
                    }
                }
                errors["days"]?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ picking = "from" }, Modifier.weight(1f)) { Text("From ${d.from}") }
                    OutlinedButton({ picking = "to" }, Modifier.weight(1f)) { Text("To ${d.to}") }
                }
                (errors["time"] ?: errors["kind"] ?: errors["form"])?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button({
                val days = d.days.sorted()
                val r = if (start.old == null) holder.addSlot(d.kind, days, d.from, d.to) else holder.editSlot(start.old, d.kind, days, d.from, d.to)
                errors = r.errors
                if (r.errors.isEmpty()) close()
            }, enabled = !saving) { Text("Save") }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
    picking?.let { which ->
        val (h, m) = (if (which == "from") d.from else d.to).split(":").map(String::toInt)
        val tp = rememberTimePickerState(h, m, is24Hour = true)
        AlertDialog(
            onDismissRequest = { picking = null },
            text = { TimePicker(tp) },
            confirmButton = {
                Button({
                    val t = "%02d:%02d".format(tp.hour, tp.minute)
                    d = if (which == "from") d.copy(from = t) else d.copy(to = t)
                    picking = null
                }) { Text("OK") }
            },
            dismissButton = { TextButton({ picking = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CapsCard(state: ScheduleScreenState.State, holder: ScheduleScreenState) {
    var school by remember(state.childId, state.caps) { mutableStateOf(state.caps.funSchoolDay?.toString().orEmpty()) }
    var weekend by remember(state.childId, state.caps) { mutableStateOf(state.caps.funWeekend?.toString().orEmpty()) }
    var errors by remember(state.childId) { mutableStateOf(emptyMap<String, String>()) }
    AppCard {
        Text("Fun time", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text("Minutes of Fun apps a day. Leave a box empty for no limit.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        for ((label, value, key) in listOf(Triple("School day", school, "fun_school_day"), Triple("Weekend", weekend, "fun_weekend"))) {
            OutlinedTextField(
                value, { v -> if (key == "fun_school_day") school = v else weekend = v }, Modifier.fillMaxWidth(),
                label = { Text("$label (minutes)") }, placeholder = { Text("No limit") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = key in errors, supportingText = { Text(errors[key] ?: if (value.isBlank()) "No limit" else "") },
            )
        }
        Button({ errors = holder.setCaps(school, weekend).errors }, Modifier.fillMaxWidth().height(52.dp), enabled = !state.saving) {
            Text(if (state.saving) "Saving…" else "Save fun time")
        }
    }
}
