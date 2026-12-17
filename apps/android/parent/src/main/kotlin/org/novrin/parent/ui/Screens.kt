package org.novrin.parent.ui

import androidx.compose.foundation.Image
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.novrin.parent.BuildConfig
import org.novrin.parent.Links
import org.novrin.parent.R
import org.novrin.parent.Tab
import org.novrin.parent.data.ChildRow
import org.novrin.parent.data.DeviceRow
import org.novrin.parent.data.HomeData
import org.novrin.parent.domain.Devices

@Composable
fun NovrinApp(vm: AppViewModel) {
    val signedIn by vm.signedIn.collectAsState()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (signedIn) {
            null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BrandMark(72.dp) }
            false -> SignInScreen(vm)
            true -> MainScreen(vm)
        }
    }
}

/** The house-and-star mark: the launcher icon's foreground on its green tile. */
@Composable
fun BrandMark(size: Dp) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.22f)).background(BrandGreen),
        contentAlignment = Alignment.Center,
    ) {
        Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, Modifier.size(size * 1.5f))
    }
}

@Composable
private fun SignInScreen(vm: AppViewModel) {
    val state by vm.signInState.collectAsState()
    var email by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BrandMark(64.dp)
        Spacer(Modifier.height(16.dp))
        Text("Novrin Parent", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Sign in with your email", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        AppCard(Modifier.widthIn(max = 480.dp)) {
            val sentTo = state.email
            if (sentTo == null) {
                Text("We will email you a 6-digit code. No password needed.")
                OutlinedTextField(
                    email, { email = it }, Modifier.fillMaxWidth(), label = { Text("Email address") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Send),
                )
                Button({ vm.sendCode(email) }, Modifier.fillMaxWidth().height(52.dp), enabled = !state.busy) {
                    Text(if (state.busy) "Sending…" else "Email me a code")
                }
            } else {
                Text("We sent a code to $sentTo. Type the 6 digits from the email.")
                OutlinedTextField(
                    code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), label = { Text("6-digit code") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                )
                Button({ vm.verify(code) }, Modifier.fillMaxWidth().height(52.dp), enabled = !state.busy) {
                    Text(if (state.busy) "Signing in…" else "Sign in")
                }
                TextButton({ code = ""; vm.changeEmail() }, enabled = !state.busy) { Text("Use a different email or send a new code") }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun MainScreen(vm: AppViewModel) {
    val tab by vm.tab.collectAsState()
    val device by vm.device.collectAsState()
    val schedule by vm.schedule.collectAsState()
    BackHandler(enabled = device != null) { vm.closeDevice() }
    val requestsState by vm.requests.state.collectAsState()
    val homeState by vm.homeState.collectAsState()
    val controls by vm.controls.collectAsState()
    val morePage by vm.morePage.collectAsState()
    BackHandler(enabled = device == null && schedule != null) { vm.closeSchedule() }
    BackHandler(enabled = device == null && schedule == null && controls != null) { vm.closeControls() }
    val data by vm.data.collectAsState()
    BackHandler(enabled = device == null && schedule == null && controls == null && data != null) { vm.closeData() }
    BackHandler(enabled = device == null && schedule == null && controls == null && data == null && morePage != null) { vm.closeMorePage() }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar {
                for (t in Tab.entries) {
                    NavigationBarItem(
                        selected = t == tab && device == null && schedule == null && controls == null && data == null && morePage == null, onClick = { vm.select(t) },
                        icon = {
                            val waiting = if (t == Tab.REQUESTS) requestsState.page?.pending?.size ?: homeState.data?.let { (it as? HomeData.Family)?.pending?.size } ?: 0 else 0
                            if (waiting > 0) BadgedBox(badge = { Badge { Text("$waiting") } }) { Icon(Icons.of(t), contentDescription = null) }
                            else Icon(Icons.of(t), contentDescription = null)
                        },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            val open = device
            if (open != null) {
                DeviceScreen(open, vm::closeDevice)
                return@Box
            }
            schedule?.let { ScheduleScreen(it, vm::closeSchedule); return@Box }
            controls?.let { ControlsScreen(it, vm::closeControls); return@Box }
            data?.let { DataScreen(it, vm::closeData); return@Box }
            morePage?.let { MorePageScreen(it, vm::closeMorePage); return@Box }
            when (tab) {
                Tab.HOME -> HomeScreen(vm)
                Tab.DEVICES -> DevicesScreen(vm.devices, { vm.openDevice(it) }, vm::closeAdd, openStep = { id, step -> vm.openDevice(id, step = step) })
                Tab.CHILDREN -> ChildrenScreen(vm.children, { vm.openDevice(it) }, openDeviceStep = { id, step -> vm.openDevice(id, step = step) }, onAddDevice = { vm.addDeviceFor(it) }, onOpenSchedule = { vm.openSchedule(it) }, onOpenControls = { vm.openControls(it) }, onOpenData = { vm.openData(it) })
                Tab.REQUESTS -> RequestsScreen(vm.requests)
                Tab.MORE -> MoreScreen(vm)
                else -> ComingSoon(tab)
            }
        }
    }
}

@Composable
private fun ComingSoon(tab: Tab, extra: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(tab.label, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        AppCard {
            Text("Coming in the next update", fontWeight = FontWeight.SemiBold)
            Text("Meanwhile, use ${Links.SITE_HOST} in your browser.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button({ openInBrowser(context, tab.siteUrl) }, Modifier.fillMaxWidth().height(52.dp)) { Text("Open ${tab.label} on the website") }
        }
        extra()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(vm: AppViewModel) {
    val state by vm.homeState.collectAsState()
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }
    LaunchedEffect(Unit) { if (state.data == null) vm.refreshHome() }
    PullToRefreshBox(isRefreshing = state.loading && state.data != null, onRefresh = vm::refreshHome, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val data = state.data
            if (data == null) {
                item {
                    if (state.loading || state.error == null) {
                        Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        AppCard {
                            Text(state.error.orEmpty())
                            Button(vm::refreshHome, Modifier.fillMaxWidth().height(52.dp)) { Text("Try again") }
                        }
                    }
                }
                return@LazyColumn
            }
            item { HomeContent(data, now, state.error) }
            if (data is HomeData.Family) {
                items(data.children, key = { it.id }) { ChildCard(it, data, now, vm::openDevice) }
            }
        }
    }
}

@Composable
private fun HomeContent(data: HomeData, now: Long, error: String?) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Updated ${Devices.ago(data.fetchedAtMs, now)}" + if (data.fromCache || error != null) " · offline" else "",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        when (data) {
            is HomeData.NoFamily -> {
                Text("Welcome to Novrin Parent", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                AppCard {
                    Text("Set up your family", fontWeight = FontWeight.SemiBold)
                    Text(
                        "First, set up your family on the website. Then add your children and their phones and laptops, and they will show here.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button({ openInBrowser(context, "https://${Links.SITE_HOST}/onboarding") }, Modifier.fillMaxWidth().height(52.dp)) {
                        Text("Set up on the website")
                    }
                }
            }
            is HomeData.Family -> if (data.children.isEmpty()) {
                Text("Welcome, ${data.firstName}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                AppCard {
                    Text("Start by adding your children", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Add each child with their class. Then you can set up their phone or laptop and see them here at a glance.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button({ openInBrowser(context, "https://${Links.SITE_HOST}/children/new") }, Modifier.fillMaxWidth().height(52.dp)) {
                        Text("Add your first child on the website")
                    }
                }
            } else {
                Text("Hello, ${data.firstName}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                val waiting = data.pending.size
                val attention = data.needsAttention(now)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Stat(Modifier.weight(1f), "$waiting", if (waiting == 1) "request waiting" else "requests waiting", waiting > 0)
                    Stat(Modifier.weight(1f), "${data.devices.size - attention}/${data.devices.size}", "devices active", attention > 0)
                }
            }
        }
    }
}

@Composable
private fun Stat(modifier: Modifier, number: String, label: String, warn: Boolean) {
    val (fg, bg) = toneColors(if (warn) Devices.Tone.WARN else Devices.Tone.MUTED)
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(if (warn) bg else MaterialTheme.colorScheme.surface).padding(16.dp)) {
        Text(number, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = if (warn) fg else MaterialTheme.colorScheme.onSurface)
        Text(label, color = if (warn) fg else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ChildCard(child: ChildRow, data: HomeData.Family, now: Long, open: (String) -> Unit) {
    val mine = data.devices.filter { it.childId == child.id }
    val asks = data.pending.filter { it.childId == child.id }
    AppCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                Text(child.name.trim().take(1).uppercase(), color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
            }
            Column {
                Text(child.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    "${data.levelNames[child.classLevel] ?: child.classLevel} · ${if (child.profileType == "early") "Early" else "Senior"}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (asks.isNotEmpty()) {
            val (fg, bg) = toneColors(Devices.Tone.WARN)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg).padding(12.dp)) {
                Text(if (asks.size == 1) "1 request waiting" else "${asks.size} requests waiting", color = fg, fontWeight = FontWeight.SemiBold)
                Text(asks.map { Devices.kindLabel(it.kind) }.distinct().joinToString(", "), color = fg)
            }
        }
        if (mine.isEmpty()) {
            Text("No device set up yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            mine.forEachIndexed { i, d ->
                if (i > 0) HorizontalDivider()
                DeviceLine(d, now) { open(d.id) }
            }
        }
    }
}

@Composable
private fun DeviceLine(d: DeviceRow, now: Long, onClick: () -> Unit) {
    val health = Devices.health(d.ownerStatus, d.lastSeen, released = false, now)
    val note = Devices.protectionNote(d.ownerStatus, d.protected, released = false)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Device, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f)) {
                Text((Devices.PLATFORM_LABELS[d.platform] ?: d.platform) + (d.model?.let { " · $it" } ?: ""), fontWeight = FontWeight.SemiBold)
                val seen = when {
                    d.ownerStatus == "pending" -> "Needs its set-up code"
                    d.lastSeen != null -> "Seen ${Devices.relativeTime(d.lastSeen, now)}"
                    else -> "Not seen yet"
                }
                Text(seen + (d.battery?.let { " · battery $it%" } ?: ""), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val (fg, bg) = toneColors(health.tone)
            Text(health.label, color = fg, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp))
        }
        note?.let {
            val (fg, bg) = toneColors(if (it.ok) Devices.Tone.OK else Devices.Tone.WARN)
            Text(it.text, color = fg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bg).padding(8.dp))
        }
    }
}

@Composable
internal fun AppCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

/** The website's More page: the sections that do not fit in the tab bar. Pages not yet in the app open on the website. */
@Composable
private fun MoreScreen(vm: AppViewModel) {
    val context = LocalContext.current
    fun site(path: String): () -> Unit = { openInBrowser(context, "https://${Links.SITE_HOST}$path") }
    val links = listOf(
        Triple("Curriculum", "What each child is learning this term", { vm.openCurriculum() }),
        Triple("Data limits", "Mobile data allowance per child", { vm.openData() }),
        Triple("Phone controls", "Apps, installing, camera and safe browsing", { vm.openControls() }),
        Triple("Schedule and apps", "Bedtime, school times, fun time and app categories", { vm.openSchedule() }),
        Triple("Settings", "Parent numbers and SMS commands", { vm.openSettings() }),
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("More", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        AppCard {
            links.forEachIndexed { i, (label, hint, onClick) ->
                if (i > 0) HorizontalDivider()
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 6.dp)) {
                    Text(label, fontWeight = FontWeight.SemiBold)
                    Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        OutlinedButton({ vm.signOut() }, Modifier.fillMaxWidth().height(52.dp)) { Text("Sign out") }
        Text("Novrin Parent ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
