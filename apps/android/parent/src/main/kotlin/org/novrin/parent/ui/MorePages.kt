package org.novrin.parent.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.novrin.parent.domain.Devices

/** A page from More open on top of the tabs. */
sealed interface MorePage {
    class Settings(val state: SettingsState) : MorePage
    class Curriculum(val state: CurriculumState) : MorePage
}

@Composable
fun MorePageScreen(page: MorePage, back: () -> Unit) = when (page) {
    is MorePage.Settings -> SettingsScreen(page.state, back)
    is MorePage.Curriculum -> CurriculumScreen(page.state, back)
}

/** The page frame: a back button and title over a pull-to-refresh list. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageFrame(title: String, back: () -> Unit, refreshing: Boolean, onRefresh: () -> Unit, content: LazyListScope.() -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back) { Icon(Icons.Back, contentDescription = "Back") }
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
        PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

private fun LazyListScope.loadingOrError(error: String?, retry: () -> Unit) = item {
    if (error == null) {
        Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    } else {
        AppCard {
            Text(error)
            Button(retry, Modifier.fillMaxWidth().height(52.dp)) { Text("Try again") }
        }
    }
}

private val muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

/** The website's Settings page: parent numbers that may send SMS commands to the children's phones. */
@Composable
fun SettingsScreen(holder: SettingsState, back: () -> Unit) {
    val s by holder.state.collectAsState()
    var phone by rememberSaveable { mutableStateOf("") }
    var canSend by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(holder) { if (s.numbers == null) holder.refresh() }
    LaunchedEffect(s.added) { if (s.added > 0) { phone = ""; canSend = true } }
    PageFrame("Settings", back, s.loading && s.numbers != null, { holder.refresh() }) {
        s.notice?.let { n ->
            item {
                val (fg, bg) = toneColors(if (s.noticeIsError) Devices.Tone.DANGER else Devices.Tone.OK)
                Text(n, color = fg, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg).padding(12.dp))
            }
        }
        val numbers = s.numbers
        if (numbers == null) {
            loadingOrError(s.error) { holder.refresh() }
            return@PageFrame
        }
        item { Text("Parent numbers", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
        item {
            AppCard {
                Text("Your children's phones accept SMS commands (like NOVRIN LOCK) only from numbers here that are allowed to send them.", color = muted)
                if (numbers.isEmpty()) Text("No numbers yet.", color = muted)
                numbers.forEach { n ->
                    HorizontalDivider()
                    Text(n.phone, fontWeight = FontWeight.SemiBold)
                    val (fg, _) = toneColors(if (n.canSendSmsCommands) Devices.Tone.OK else Devices.Tone.MUTED)
                    Text(if (n.canSendSmsCommands) "Can send SMS commands" else "No SMS commands", color = fg)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ holder.setSmsCommands(n.id, !n.canSendSmsCommands) }, enabled = !s.busy) {
                            Text(if (n.canSendSmsCommands) "Stop SMS commands" else "Allow SMS commands")
                        }
                        OutlinedButton({ holder.remove(n.id) }, enabled = !s.busy) { Text("Remove") }
                    }
                }
            }
        }
        item {
            AppCard {
                OutlinedTextField(
                    phone, { phone = it.take(24) }, Modifier.fillMaxWidth(), label = { Text("Phone number") },
                    placeholder = { Text("0803 123 4567") }, singleLine = true, isError = s.phoneError != null,
                    supportingText = s.phoneError?.let { e -> { Text(e) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(canSend, { canSend = it })
                    Text("Can send SMS commands")
                }
                Button({ holder.add(phone, canSend) }, Modifier.fillMaxWidth().height(52.dp), enabled = !s.busy && phone.isNotBlank()) {
                    Text(if (s.busy) "Saving…" else "Add number")
                }
            }
        }
    }
}

/** The website's Curriculum page, read only: class, then subject and term, then the term's 13 weeks. */
@Composable
fun CurriculumScreen(holder: CurriculumState, back: () -> Unit) {
    val s by holder.state.collectAsState()
    LaunchedEffect(holder) { if (s.index == null) holder.refresh() }
    PageFrame("Curriculum", back, s.loading && s.index != null, { holder.refresh() }) {
        val index = s.index
        if (index == null) {
            loadingOrError(s.error) { holder.refresh() }
            return@PageFrame
        }
        s.error?.let { e -> item { Text(e, color = MaterialTheme.colorScheme.error) } }
        item { Text("Class", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in index.classLevels) FilterChip(c.code == s.classCode, { holder.selectClass(c.code) }, label = { Text(c.name) })
            }
        }
        if (s.classCode != null) {
            item { Text("Subject", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (sub in s.classSubjects) FilterChip(sub.id == s.subjectId, { holder.selectSubject(sub.id) }, label = { Text(sub.name) })
                }
            }
        }
        val subject = s.subject
        if (subject == null) {
            item { Text("Choose a class, then a subject and a term.", color = muted) }
            return@PageFrame
        }
        item { Text("Term", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in 1..3) FilterChip(t == s.term, { holder.selectTerm(t) }, label = { Text("Term $t") })
            }
        }
        val term = s.term ?: return@PageFrame
        item { Text("${subject.name}, Term $term", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
        val weeks = s.weeks
        if (weeks == null) {
            if (s.error == null) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
            return@PageFrame
        }
        items(weeks, key = { it.week }) { w -> AppCard { WeekRow(w) } }
    }
}

@Composable
private fun WeekRow(w: org.novrin.parent.domain.Curriculum.TermWeek) {
    Row {
        Text("${w.week}", style = MaterialTheme.typography.titleMedium, color = muted, modifier = Modifier.width(32.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Week ${w.week}" + (w.label?.let { " · $it" } ?: ""), fontWeight = FontWeight.SemiBold)
            if (w.label == null && w.topics.isEmpty()) Text("No topics yet.", color = muted)
            for (t in w.topics) {
                Text(t.title + if (t.status == "draft") " · Draft" else "")
                for (sub in t.subtopics) Text("• $sub", color = muted, modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
}
