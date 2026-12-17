package org.novrin.kids.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.novrin.kids.R
import org.novrin.kids.rules.ScheduleMode
import org.novrin.kids.store.EnrolmentState
import org.novrin.kids.sync.AskResult
import org.novrin.kids.sync.Enroller
import org.novrin.kids.sync.InstallAsk
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the setup-code button reports back: the words to show, and whether they are good news. */
data class SetupResult(val message: String, val ok: Boolean)

/** The one thing the big card at the top tells the child, most urgent first. */
enum class Mood { RELEASED, PROBLEM, LOCKED, BEDTIME, SET_UP, NOT_PROTECTED, ALL_GOOD }

fun moodOf(s: Status): Mood = when {
    s.released -> Mood.RELEASED
    s.enrolment == EnrolmentState.STORE_UNREADABLE -> Mood.PROBLEM
    s.locked -> Mood.LOCKED
    s.bedtime -> Mood.BEDTIME
    s.enrolment == EnrolmentState.NOT_ENROLLED -> Mood.SET_UP
    !s.deviceOwner -> Mood.NOT_PROTECTED
    else -> Mood.ALL_GOOD
}

/** The calm setup-mode line for grown-ups, or null when setup mode is off. */
fun setupModeLine(s: Status, zone: ZoneId = ZoneId.systemDefault()): String? {
    if (!s.setupMode) return null
    val until = if (s.enrolment == EnrolmentState.NOT_ENROLLED) {
        "this phone is set up"
    } else {
        DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(s.setupModeUntil).atZone(zone))
    }
    return "Setup mode until $until: accounts can be added and USB debugging is allowed"
}

/**
 * The schedule line under the big card: "Now: Free time · Fun time left: 35 min", or "Bedtime until 06:00" while a
 * BEDTIME command is in force; null when the schedule is not applied. No fun-time part when fun time is unlimited, and
 * [FUN_NOT_MEASURED] in its place when the phone has no usage access.
 */
fun scheduleLine(s: Status): String? {
    s.bedtimeUntil?.let { return "Bedtime until ${DateTimeFormatter.ofPattern("HH:mm").format(it)}" }
    val now = s.schedule ?: return null
    val name = when (now.mode) {
        ScheduleMode.BEDTIME -> return "Now: Bedtime"
        ScheduleMode.QUIET -> "Quiet time"
        ScheduleMode.SCHOOL -> "School"
        ScheduleMode.HOMEWORK -> "Homework"
        ScheduleMode.FREE -> "Free time"
    }
    val left = now.funMinutesLeft ?: return "Now: $name"
    if (!now.funMeasured) return "Now: $name · $FUN_NOT_MEASURED"
    return "Now: $name · Fun time left: $left min"
}

const val FUN_NOT_MEASURED = "Fun time isn't measured on this phone yet"

/** What a grown-up reads after "Set up this phone": what happened and what to do next (DEVICE_SYNC.md section 1). */
fun enrolResult(outcome: Enroller.Outcome): SetupResult = when (outcome) {
    Enroller.Outcome.ENROLLED -> SetupResult("Done! This phone is now linked to Novrin Parent.", ok = true)
    Enroller.Outcome.ALREADY_ENROLLED -> SetupResult("This phone is already linked to Novrin Parent. Nothing more to do.", ok = true)
    Enroller.Outcome.MALFORMED_CODE -> SetupResult("A setup code has 8 numbers. Check it and type it again.", ok = false)
    Enroller.Outcome.BAD_CODE -> SetupResult(
        "That code did not work. Check the 8 numbers and try again. If it still fails, the code may be used or more " +
            "than 30 minutes old: in Novrin Parent, find this phone (it says Waiting to be set up), tap Get a new code " +
            "and type the new code here. If it already shows Active but this phone is not linked, tap Remove device there and use Add a device.",
        ok = false,
    )
    Enroller.Outcome.TRY_LATER -> SetupResult(
        "Too many wrong codes were tried. Wait 10 minutes, then try again. If the code is more than 30 minutes old by " +
            "then, tap Get a new code on this phone in Novrin Parent (it says Waiting to be set up) and type the new code.",
        ok = false,
    )
    Enroller.Outcome.OFFLINE -> SetupResult(
        "Could not reach Novrin. Check this phone has Wi-Fi or mobile data, then tap Set up this phone again. " +
            "The code still works for 30 minutes from when it was made.",
        ok = false,
    )
    Enroller.Outcome.SERVER_ERROR -> SetupResult(
        "Novrin had a problem linking this phone. Wait a minute, then tap Set up this phone again. " +
            "The code still works for 30 minutes from when it was made.",
        ok = false,
    )
    Enroller.Outcome.STORE_UNREADABLE -> SetupResult(
        "This phone's Novrin settings cannot be read, so it cannot be linked. The phone needs to be set up again.",
        ok = false,
    )
}

/**
 * While a setup code from the QR setup has not been redeemed yet (SyncWorker retries it by itself after no internet,
 * too many tries or a server problem; the cause is not kept, so the text fits all three); null otherwise.
 */
fun enrolWaitingLine(s: Status): String? =
    if (s.enrolCodeWaiting && s.enrolment == EnrolmentState.NOT_ENROLLED) ENROL_WAITING_MESSAGE else null

const val ENROL_WAITING_MESSAGE =
    "Linking to Novrin Parent with the setup code from the QR code. Novrin will try the setup code again by itself " +
        "in a few minutes. If this phone is not linked within 30 minutes, tap Get a new code on this phone in Novrin " +
        "Parent (it says Waiting to be set up) and type the new code below."

/** Keeps only the digits 0-9 of what was typed or pasted, at most the 8 a setup code has. */
fun cleanSetupCode(raw: String): String = raw.filter { it in '0'..'9' }.take(SETUP_CODE_LENGTH)

private const val SETUP_CODE_LENGTH = 8

/** What the status screen says once a `release` command removed Novrin's control. */
const val RELEASED_MESSAGE = "Novrin has been removed from this phone. You can uninstall it now."

@Composable
fun StatusScreen(
    s: Status,
    enrol: suspend (String) -> SetupResult,
    uninstall: () -> Unit,
    askInstall: suspend (String, String) -> AskResult,
    openSetup: () -> Unit = {},
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Header()
            MoodCard(moodOf(s))
            if (!s.released) scheduleLine(s)?.let { Text(it, style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth()) }
            if (s.released) {
                // Nothing else applies any more: the only thing left to do is uninstall.
                Button(onClick = uninstall, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text("Uninstall Novrin Kids")
                }
            } else {
                if (s.offerPhoneSetup) PhoneSetupCard(s.deviceOwner, openSetup)
                // Shown only until the phone is enrolled (DEVICE_SYNC.md section 1).
                enrolWaitingLine(s)?.let { Text(it, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth()) }
                if (s.enrolment == EnrolmentState.NOT_ENROLLED) SetupCodeEntry(enrol)
                AskInstallCard(s.enrolment == EnrolmentState.ENROLLED, askInstall)
                ProtectedCard(s)
                GrownUpsCard(s)
            }
        }
    }
}

@Composable
private fun Header() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Brand.Yellow),
        )
        Spacer(Modifier.width(16.dp))
        Column {
            Text(
                "Novrin Kids",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "Hello! Your family keeps this phone safe.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private class MoodLook(
    @DrawableRes val icon: Int,
    val title: String,
    val body: String,
    val container: Color,
    val content: Color,
    val badge: Color,
    val onBadge: Color,
)

@Composable
private fun moodLook(m: Mood): MoodLook {
    val c = MaterialTheme.colorScheme
    return when (m) {
        Mood.RELEASED -> MoodLook(
            R.drawable.ic_shield_check, "Novrin removed", RELEASED_MESSAGE,
            c.secondaryContainer, c.onSecondaryContainer, c.secondary, c.onSecondary,
        )
        Mood.PROBLEM -> MoodLook(
            R.drawable.ic_warning, "Something went wrong", "Ask a grown-up to set this phone up again.",
            c.errorContainer, c.onErrorContainer, c.error, c.onError,
        )
        Mood.LOCKED -> MoodLook(
            R.drawable.ic_lock, "Phone locked", "Your apps are resting. Ask a grown-up to unlock them.",
            c.errorContainer, c.onErrorContainer, c.error, c.onError,
        )
        Mood.BEDTIME -> MoodLook(
            R.drawable.ic_moon, "Bedtime", "Time to rest. Your apps come back after bedtime.",
            c.tertiaryContainer, c.onTertiaryContainer, c.tertiary, c.onTertiary,
        )
        Mood.SET_UP -> MoodLook(
            R.drawable.ic_key, "Let's set up!", "Ask a grown-up to type the code from Novrin Parent.",
            c.secondaryContainer, c.onSecondaryContainer, c.secondary, c.onSecondary,
        )
        Mood.NOT_PROTECTED -> MoodLook(
            R.drawable.ic_warning, "Almost ready", "A grown-up needs to finish setting up this phone.",
            c.secondaryContainer, c.onSecondaryContainer, c.secondary, c.onSecondary,
        )
        Mood.ALL_GOOD -> MoodLook(
            R.drawable.ic_shield_check, "All good!", "Your phone is safe. Have fun and learn lots!",
            c.primaryContainer, c.onPrimaryContainer, c.primary, c.onPrimary,
        )
    }
}

@Composable
private fun MoodCard(m: Mood) {
    val look = moodLook(m)
    Card(
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = look.container, contentColor = look.content),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(72.dp).clip(CircleShape).background(look.badge),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(look.icon), contentDescription = null, tint = look.onBadge, modifier = Modifier.size(40.dp))
            }
            Spacer(Modifier.width(20.dp))
            Column {
                Text(look.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.size(4.dp))
                Text(look.body, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

/** Opens the on-phone setup checklist (no laptop); "Continue" once Novrin is the manager but accounts are left. */
@Composable
private fun PhoneSetupCard(deviceOwner: Boolean, openSetup: () -> Unit) {
    SectionCard {
        Text("Set up this phone", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(
            if (deviceOwner) "Finish the last setup steps: sign your accounts back in."
            else "For grown-ups: make Novrin the phone manager, step by step, without a laptop.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = openSetup,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
        ) {
            Text(if (deviceOwner) "Continue the setup steps" else "Start the setup steps")
        }
    }
}

@Composable
internal fun SetupCodeEntry(enrol: suspend (String) -> SetupResult) {
    var code by rememberSaveable { mutableStateOf("") }
    var result by remember { mutableStateOf<SetupResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ready = !busy && Enroller.normaliseCode(code) != null
    val submit = {
        busy = true
        result = null
        scope.launch {
            result = enrol(code)
            busy = false
        }
        Unit
    }
    val failed = result?.ok == false

    SectionCard {
        Text("Setup code", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(
            "For grown-ups: open Novrin Parent, make a setup code and type its 8 numbers here.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = code,
            onValueChange = { v ->
                code = cleanSetupCode(v)
                result = null
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            singleLine = true,
            isError = failed,
            textStyle = MaterialTheme.typography.headlineMedium.copy(
                textAlign = TextAlign.Center,
                letterSpacing = 4.sp,
                fontWeight = FontWeight.Bold,
            ),
            placeholder = {
                Text(
                    "0000 0000",
                    style = MaterialTheme.typography.headlineMedium.copy(letterSpacing = 4.sp),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            visualTransformation = FourFourGrouping,
            supportingText = {
                val r = result
                when {
                    r != null -> Text(r.message, color = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                    else -> Text("${code.length} of $SETUP_CODE_LENGTH numbers")
                }
            },
            shape = MaterialTheme.shapes.medium,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (ready) submit() }),
        )
        Button(
            onClick = submit,
            enabled = ready,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(24.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 3.dp)
                Spacer(Modifier.width(12.dp))
                Text("Setting up...")
            } else {
                Text("Set up this phone")
            }
        }
    }
}

/** "Ask to install an app": the child names the app (package name optional); a parent decides in Novrin Parent. */
@Composable
private fun AskInstallCard(linked: Boolean, askInstall: suspend (String, String) -> AskResult) {
    var open by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var pkg by rememberSaveable { mutableStateOf("") }
    var result by remember { mutableStateOf<AskResult?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ready = !busy && name.isNotBlank()
    val submit = {
        busy = true
        result = null
        scope.launch {
            val r = askInstall(name, pkg)
            result = r
            if (r.ok) { name = ""; pkg = ""; open = false }
            busy = false
        }
        Unit
    }

    SectionCard {
        Text("Ask to install an app", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        if (!linked) {
            Text(InstallAsk.NOT_LINKED, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (!open) {
            result?.let { Text(it.message, color = MaterialTheme.colorScheme.primary) }
            Button(
                onClick = { open = true; result = null },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            ) { Text("Ask to install an app") }
        } else {
            AskInstallFields(name, pkg, busy, ready, result, { name = it.take(100); result = null }, { pkg = it.take(255); result = null }, submit) {
                open = false
                result = null
            }
        }
    }
}

@Composable
private fun AskInstallFields(
    name: String,
    pkg: String,
    busy: Boolean,
    ready: Boolean,
    result: AskResult?,
    onName: (String) -> Unit,
    onPkg: (String) -> Unit,
    submit: () -> Unit,
    cancel: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = name,
            onValueChange = onName,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            singleLine = true,
            label = { Text("App name") },
            shape = MaterialTheme.shapes.medium,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            value = pkg,
            onValueChange = onPkg,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy,
            singleLine = true,
            label = { Text("Package name (if you know it)") },
            shape = MaterialTheme.shapes.medium,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (ready) submit() }),
        )
        result?.let { r -> Text(r.message, color = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
        Button(
            onClick = submit,
            enabled = ready,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) { Text(if (busy) "Asking..." else "Ask") }
        TextButton(onClick = cancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

/** Shows "12345678" as "1234 5678"; the field itself keeps only the digits. */
private object FourFourGrouping : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.length <= 4) return TransformedText(text, OffsetMapping.Identity)
        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = if (offset > 4) offset + 1 else offset
            override fun transformedToOriginal(offset: Int) = if (offset > 4) offset - 1 else offset
        }
        return TransformedText(AnnotatedString(raw.substring(0, 4) + " " + raw.substring(4)), mapping)
    }
}

@Composable
private fun ProtectedCard(s: Status) {
    val protected = s.deviceOwner && s.uninstallBlocked
    val c = MaterialTheme.colorScheme
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = if (protected) c.primary else c.errorContainer,
            contentColor = if (protected) c.onPrimary else c.onErrorContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painterResource(if (protected) R.drawable.ic_shield_check else R.drawable.ic_warning),
                contentDescription = null,
                modifier = Modifier.size(36.dp),
            )
            Spacer(Modifier.width(16.dp))
            Column {
                Text(if (protected) "Protected" else "Not protected", style = MaterialTheme.typography.titleLarge)
                Text(
                    if (protected) "This phone's safety settings are on." else "The safety settings are not on yet.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun GrownUpsCard(s: Status) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    var showLicences by rememberSaveable { mutableStateOf(false) }
    val on = s.protections.count { it.second }
    SectionCard {
        Text("For grown-ups", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        setupModeLine(s)?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        FactRow("Linked to Novrin Parent", enrolmentLabel(s.enrolment), s.enrolment == EnrolmentState.ENROLLED)
        FactRow("Parent phone numbers", s.parentNumbers.toString(), s.parentNumbers > 0)
        if (s.parentNumbersMissing) {
            Text(
                "Parent numbers not received. Check Novrin Parent, Settings.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        FactRow("SMS commands", if (s.smsPermission) "Ready" else "Not allowed", s.smsPermission)
        FactRow("Device Owner", yesNo(s.deviceOwner), s.deviceOwner)
        FactRow("Cannot be uninstalled", yesNo(s.uninstallBlocked), s.uninstallBlocked)
        FactRow("Locked", yesNo(s.locked), null)
        FactRow("Bedtime", yesNo(s.bedtime), null)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        TextButton(
            onClick = { showAll = !showAll },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(
                (if (showAll) "Hide protections" else "Show protections") + " ($on of ${s.protections.size} on)",
            )
        }
        if (showAll) s.protections.forEach { (p, active) -> CheckRow(p.label, active) }
        TextButton(
            onClick = { showLicences = true },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) { Text("Licences") }
    }
    if (showLicences) LicencesDialog { showLicences = false }
}

@Composable
private fun LicencesDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Licences") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Novrin Kids is licensed under the Apache License 2.0.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "This app includes spake2-android 3.0.0 by Muntashir Al-Islam, licensed under the " +
                        "GNU LGPL 3.0, used unmodified. Its source code: https://github.com/MuntashirAkon/spake2-java",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
    )
}

/** A label with its value; the value is green when good, red when not, plain when neither ([good] null). */
@Composable
private fun FactRow(label: String, value: String, good: Boolean?) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        val (bg, fg) = when (good) {
            true -> c.primaryContainer to c.onPrimaryContainer
            false -> c.errorContainer to c.onErrorContainer
            null -> c.surfaceVariant to c.onSurfaceVariant
        }
        Text(
            value,
            style = MaterialTheme.typography.labelLarge,
            color = fg,
            textAlign = TextAlign.End,
            modifier = Modifier
                .weight(1f, fill = false)
                .clip(RoundedCornerShape(50))
                .background(bg)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun CheckRow(label: String, on: Boolean) {
    val c = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(28.dp).clip(CircleShape).background(if (on) c.primary else c.errorContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(if (on) R.drawable.ic_check else R.drawable.ic_close),
                contentDescription = if (on) "On" else "Off",
                tint = if (on) c.onPrimary else c.error,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun enrolmentLabel(e: EnrolmentState) = when (e) {
    EnrolmentState.ENROLLED -> "Yes"
    EnrolmentState.NOT_ENROLLED -> "Not yet"
    EnrolmentState.STORE_UNREADABLE -> "Settings unreadable, SMS commands are ignored"
}

private fun yesNo(b: Boolean) = if (b) "Yes" else "No"
