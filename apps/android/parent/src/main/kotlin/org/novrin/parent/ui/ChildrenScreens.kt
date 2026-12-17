package org.novrin.parent.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.novrin.parent.data.ChildDetail
import org.novrin.parent.domain.ChildForm
import org.novrin.parent.domain.Devices

/** The Children tab: the list, a child's page, or the add / edit form, with one snackbar for results. */
@Composable
fun ChildrenScreen(holder: ChildrenState, openDevice: (String) -> Unit, openDeviceStep: (String, PendingStep) -> Unit = { id, _ -> openDevice(id) }, onAddDevice: (String) -> Unit, onOpenSchedule: (String) -> Unit, onOpenControls: (String) -> Unit, onOpenData: (String) -> Unit) {
    val page by holder.page.collectAsState()
    val form by holder.form.collectAsState()
    val message by holder.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    BackHandler(enabled = form != null || page != null) { if (form != null) holder.closeForm() else holder.closePage() }
    LaunchedEffect(message) {
        val m = message ?: return@LaunchedEffect
        snackbar.showSnackbar(m, withDismissAction = true, duration = SnackbarDuration.Long)
        holder.messageShown()
    }
    Box(Modifier.fillMaxSize()) {
        val f = form
        val p = page
        when {
            f != null -> ChildFormScreen(f, holder)
            p != null -> ChildPage(p, holder, openDevice, openDeviceStep, onAddDevice, onOpenSchedule, onOpenControls, onOpenData)
            else -> ChildrenList(holder)
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun Header(title: String, back: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) IconButton(back) { Icon(Icons.Back, contentDescription = "Back") }
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = if (back == null) 12.dp else 0.dp))
    }
}

@Composable
private fun Loading(loading: Boolean, error: String?, retry: () -> Unit) {
    if (loading || error == null) {
        Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    } else {
        AppCard {
            Text(error)
            Button(retry, Modifier.fillMaxWidth().height(52.dp)) { Text("Try again") }
        }
    }
}

@Composable
private fun Updated(fetchedAtMs: Long, offline: Boolean) {
    val now = rememberNow()
    Text(
        "Updated ${Devices.ago(fetchedAtMs, now)}" + if (offline) " · offline" else "",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Avatar(name: String) {
    Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        Text(name.trim().take(1).uppercase(), color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
    }
}

private fun profileLabel(p: String) = if (p == "early") "Early" else "Senior"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChildrenList(holder: ChildrenState) {
    val state by holder.list.collectAsState()
    LaunchedEffect(holder) { holder.refresh() }
    PullToRefreshBox(isRefreshing = state.loading && state.list != null, onRefresh = { holder.refresh() }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Children", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Button({ holder.startAdd() }) { Text("Add child") }
                }
            }
            val list = state.list
            if (list == null) {
                item { Loading(state.loading, state.error) { holder.refresh() } }
                return@LazyColumn
            }
            item { Updated(list.fetchedAtMs, list.fromCache || state.error != null) }
            if (list.children.isEmpty()) {
                item {
                    AppCard {
                        Text("No children yet", fontWeight = FontWeight.SemiBold)
                        Text("Add each child with their class, so Novrin can set up their subjects.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button({ holder.startAdd() }, Modifier.fillMaxWidth().height(52.dp)) { Text("Add child") }
                    }
                }
            }
            items(list.children, key = { it.id }) { c ->
                val devices = list.deviceCounts[c.id] ?: 0
                AppCard(Modifier.clip(RoundedCornerShape(16.dp)).clickable { holder.open(c.id) }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Avatar(c.name)
                        Column(Modifier.weight(1f)) {
                            Text(c.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${list.levelNames[c.classLevel] ?: c.classLevel} · ${if (devices == 1) "1 device" else "$devices devices"}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.Chevron, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChildPage(
    page: ChildrenState.PageState, holder: ChildrenState, openDevice: (String) -> Unit, openDeviceStep: (String, PendingStep) -> Unit, onAddDevice: (String) -> Unit, onOpenSchedule: (String) -> Unit, onOpenControls: (String) -> Unit,
    onOpenData: (String) -> Unit,
) {
    LaunchedEffect(page.childId) { holder.refreshPage() }
    Column(Modifier.fillMaxSize()) {
        Header(page.detail?.child?.name ?: "Child", holder::closePage)
        PullToRefreshBox(isRefreshing = page.loading && page.detail != null, onRefresh = { holder.refreshPage() }, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val d = page.detail
                if (page.gone) {
                    item {
                        AppCard {
                            Text("This child is no longer in your family.")
                            Button(holder::closePage, Modifier.fillMaxWidth().height(52.dp)) { Text("Back to children") }
                        }
                    }
                    return@LazyColumn
                }
                if (d == null) {
                    item { Loading(page.loading, page.error) { holder.refreshPage() } }
                    return@LazyColumn
                }
                item { Updated(d.fetchedAtMs, d.fromCache || page.error != null) }
                item { ChildDetails(d, holder) }
                item {
                    Button({ onOpenSchedule(d.child.id) }, Modifier.fillMaxWidth().height(52.dp)) { Text("Schedule and apps") }
                }
                item {
                    Button({ onOpenControls(d.child.id) }, Modifier.fillMaxWidth().height(52.dp)) { Text("Phone controls") }
                }
                item {
                    Button({ onOpenData(d.child.id) }, Modifier.fillMaxWidth().height(52.dp)) { Text("Data limits") }
                }
                item { ChildDevices(d, openDevice, openDeviceStep, onAddDevice) }
            }
        }
    }
}

@Composable
private fun ChildDetails(d: ChildDetail, holder: ChildrenState) {
    val c = d.child
    AppCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Avatar(c.name)
            Column(Modifier.weight(1f)) {
                Text(c.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    "${d.levelName} · ${profileLabel(c.profileType)}" + (c.birthYear?.let { " · born $it" } ?: "") +
                        " · ${d.subjectIds.size} subjects",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        OutlinedButton({ holder.startEdit() }, Modifier.fillMaxWidth().height(52.dp)) { Text("Edit child") }
    }
}

@Composable
private fun ChildDevices(d: ChildDetail, openDevice: (String) -> Unit, openDeviceStep: (String, PendingStep) -> Unit, onAddDevice: (String) -> Unit) {
    val now = rememberNow()
    AppCard {
        Text("${d.child.name}'s devices", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        if (d.devices.isEmpty()) {
            Text("No devices yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        d.devices.forEachIndexed { i, dev ->
            if (i > 0) HorizontalDivider()
            val health = Devices.health(dev.ownerStatus, dev.lastSeen, released = dev.id in d.released, now)
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { openDevice(dev.id) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Device, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    Text(Devices.PLATFORM_LABELS[dev.platform] ?: dev.platform, fontWeight = FontWeight.SemiBold)
                    dev.model?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (dev.ownerStatus == "pending") Text(WAITING_LINE, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val (fg, bg) = toneColors(health.tone)
                if (dev.ownerStatus != "pending") {
                    Text(health.label, color = fg, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp))
                }
                Icon(Icons.Chevron, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (dev.ownerStatus == "pending") PendingButtons({ openDeviceStep(dev.id, PendingStep.NEW_CODE) }, { openDeviceStep(dev.id, PendingStep.CANCEL) })
        }
        OutlinedButton({ onAddDevice(d.child.id) }, Modifier.fillMaxWidth().height(52.dp)) { Text("Add a device") }
    }
}

@Composable
private fun Option(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun FieldError(text: String?) {
    text?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun SectionTitle(text: String) = Text(text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)

/** Add child / Edit child, with the website's fields, choices and words (components/ChildForm.tsx). */
@Composable
private fun ChildFormScreen(f: ChildrenState.FormState, holder: ChildrenState) {
    val adding = f.childId == null
    Column(Modifier.fillMaxSize().imePadding()) {
        Header(if (adding) "Add child" else "Edit child", holder::closeForm)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val options = f.options
            if (options == null) {
                item { Loading(f.loadError == null, f.loadError) { if (adding) holder.startAdd() else holder.startEdit() } }
                return@LazyColumn
            }
            item {
                AppCard {
                    SectionTitle("Details")
                    OutlinedTextField(f.name, holder::setName, Modifier.fillMaxWidth(), label = { Text("Child's name") }, singleLine = true, isError = "name" in f.errors)
                    FieldError(f.errors["name"])
                    OutlinedTextField(
                        f.birthYear, holder::setBirthYear, Modifier.fillMaxWidth(), label = { Text("Year of birth (optional)") }, singleLine = true,
                        isError = "birth_year" in f.errors, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    FieldError(f.errors["birth_year"])
                    Text("Profile", fontWeight = FontWeight.SemiBold)
                    Option("Senior (reads well, JSS and above)", f.profile == "senior") { holder.setProfile("senior") }
                    Option("Early (KG and lower primary, simpler screens)", f.profile == "early") { holder.setProfile("early") }
                    FieldError(f.errors["profile_type"])
                }
            }
            val ofClass = options.subjects.filter { it.classLevel == f.classLevel }
            item {
                AppCard {
                    SectionTitle("Class")
                    options.levels.forEach { l -> Option(l.name, f.classLevel == l.code) { holder.setClass(l.code) } }
                    FieldError(f.errors["class_level"])
                    if (f.classLevel.isNotEmpty() && ofClass.isEmpty()) {
                        Text("Subjects for this class are not loaded yet. You can still add the child; subjects will come later.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (ofClass.isNotEmpty()) {
                item {
                    AppCard {
                        SectionTitle("Subjects")
                        val core = ofClass.filter { it.category == "core" }
                        if (core.isNotEmpty()) {
                            Text("Subjects for ${ChildForm.CURRENT_SESSION}. Every child in this class takes: ${core.joinToString(", ") { it.name }}.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        for (g in ofClass.mapNotNull { it.chooseGroup?.takeIf(String::isNotEmpty) }.distinct()) {
                            Text("${ChildForm.CHOOSE_GROUP_LABELS[g] ?: g} (choose one)", fontWeight = FontWeight.SemiBold)
                            ofClass.filter { it.chooseGroup == g }.forEach { s -> Option(s.name, f.picks[g] == s.id) { holder.pick(g, s.id) } }
                            FieldError(f.errors["pick_$g"])
                        }
                        val optional = ofClass.filter { it.category == "optional" && it.chooseGroup.isNullOrEmpty() }
                        if (optional.isNotEmpty()) {
                            Text("Optional subjects", fontWeight = FontWeight.SemiBold)
                            optional.forEach { s ->
                                val on = s.id in f.optional
                                Row(
                                    Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = { holder.toggleOptional(s.id) }).padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(on, onCheckedChange = null)
                                    Text(s.name, Modifier.padding(start = 8.dp))
                                }
                            }
                            FieldError(f.errors["optional"])
                        }
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FieldError(f.errors["form"])
                    Button({ holder.save() }, Modifier.fillMaxWidth().height(52.dp), enabled = !f.saving) {
                        Text(if (f.saving) "Saving…" else if (adding) "Add child" else "Save changes")
                    }
                }
            }
        }
    }
}
