package org.novrin.parent.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.novrin.parent.domain.ScheduleRules

/** The picker's search, system-apps toggle and typed package, and what it shows for them. */
data class AppPickerState(val query: String = "", val showSystem: Boolean = false, val typed: String = "") {
    /** The rows to list: shown rows matching the search (ScheduleRules.filter). */
    fun visible(rows: List<ScheduleRules.AppRow>) = ScheduleRules.filter(rows, query, showSystem)

    /** The typed package once it passes ScheduleRules' check, or the reason it does not. */
    fun typedPackage(): Pair<String?, String?> = when (val c = ScheduleRules.checkCategory(typed, "fun")) {
        is ScheduleRules.Checked.Ok -> c.value.first to null
        is ScheduleRules.Checked.Errors -> null to c.errors.values.first()
    }
}

/**
 * Pick an app from the child's phones: a search box, "Show system apps", each app's name with its package in small type
 * (and "(not installed)" when no phone reports it), and a box to add an app that isn't installed by its package name.
 * [trailing] is shown at the end of each row (such as its category); [onPick] gets the chosen package, [onTyped] a typed
 * one once [checkTyped] passes it (by default ScheduleRules' package check, then [onPick]).
 */
@Composable
fun AppPicker(
    rows: List<ScheduleRules.AppRow>,
    enabled: Boolean,
    onPick: (String) -> Unit,
    trailing: @Composable (ScheduleRules.AppRow) -> Unit = {},
    typedTitle: String = "Add an app that isn't installed",
    typedButton: String = "Add app",
    typedLabel: String = "Package name, e.g. com.zhiliaoapp.musically",
    checkTyped: (String) -> Pair<String?, String?> = { AppPickerState(typed = it).typedPackage() },
    onTyped: (String) -> Unit = onPick,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    var typed by rememberSaveable { mutableStateOf("") }
    var typedError by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = AppPickerState(query, showSystem, typed)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search apps") }, singleLine = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Show system apps", Modifier.weight(1f))
            Switch(showSystem, { showSystem = it })
        }
        val visible = picker.visible(rows)
        if (visible.isEmpty()) Text("No apps to show.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (a in visible) {
            Row(
                Modifier.fillMaxWidth().clickable(enabled = enabled) { onPick(a.pkg) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(a.name + if (a.installed) "" else " (not installed)", fontWeight = FontWeight.SemiBold)
                    Text(a.pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                trailing(a)
            }
        }
        Text(typedTitle, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            typed, { typed = it; typedError = null }, Modifier.fillMaxWidth(), label = { Text(typedLabel) },
            singleLine = true, isError = typedError != null, supportingText = typedError?.let { { Text(it) } },
        )
        OutlinedButton(
            {
                val (pkg, error) = checkTyped(typed)
                typedError = error
                if (pkg != null) {
                    onTyped(pkg)
                    typed = ""
                }
            },
            Modifier.fillMaxWidth().height(52.dp), enabled = enabled,
        ) { Text(typedButton) }
    }
}
