package org.novrin.parent.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import org.novrin.parent.domain.Devices
import org.novrin.parent.domain.Requests

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RequestsScreen(requests: RequestsState) {
    val s by requests.state.collectAsState()
    val now = System.currentTimeMillis()
    LaunchedEffect(Unit) { requests.refresh() }
    PullToRefreshBox(isRefreshing = s.loading && s.page != null, onRefresh = { requests.refresh() }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text("Requests", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }
            item { NotificationsAsk() }
            s.notice?.let { n ->
                item {
                    val (fg, bg) = toneColors(if (s.noticeIsError) Devices.Tone.DANGER else Devices.Tone.OK)
                    Text(n, color = fg, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(bg).padding(12.dp))
                }
            }
            val page = s.page
            if (page == null) {
                item {
                    if (s.error == null) {
                        Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        AppCard {
                            Text(s.error.orEmpty())
                            Button({ requests.refresh() }, Modifier.fillMaxWidth().height(52.dp)) { Text("Try again") }
                        }
                    }
                }
                return@LazyColumn
            }
            item { Text("Waiting for you", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            if (page.pending.isEmpty()) item { AppCard { Text("No requests waiting.", color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            items(page.pending, key = { it.id }) { r ->
                val child = page.names[r.childId] ?: "Child"
                val detail = Requests.describeDetail(r.kind, r.detail)
                AppCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$child: ${Devices.kindLabel(r.kind)}", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        Text(Devices.relativeTime(r.createdAt, now), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (detail.isNotEmpty()) Text(detail)
                    val busy = s.deciding != null
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button({ requests.decide(r.id, approve = true) }, Modifier.weight(1f).height(52.dp), enabled = !busy) { Text("Approve") }
                        OutlinedButton({ requests.decide(r.id, approve = false) }, Modifier.weight(1f).height(52.dp), enabled = !busy) { Text("Deny") }
                    }
                }
            }
            item { Text("Recently decided", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            if (page.decided.isEmpty()) {
                item { Text("Nothing decided yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            } else {
                item {
                    AppCard {
                        page.decided.forEachIndexed { i, r ->
                            if (i > 0) HorizontalDivider()
                            val detail = Requests.describeDetail(r.kind, r.detail)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text("${page.names[r.childId] ?: "Child"}: ${Devices.kindLabel(r.kind)}")
                                    Text(
                                        detail + (if (detail.isNotEmpty()) " · " else "") + "asked ${Devices.relativeTime(r.createdAt, now)}" +
                                            (r.decidedAt?.let { ", decided ${Devices.relativeTime(it, now)}" } ?: ""),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                val approved = r.status == "approved"
                                val (fg, bg) = toneColors(if (approved) Devices.Tone.OK else Devices.Tone.MUTED)
                                Text(
                                    if (approved) "Approved" else "Denied", color = fg, style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Asks once, with a plain reason, to show notifications for new requests (Android 13 and later). */
@Composable
private fun NotificationsAsk() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("novrin_parent", Context.MODE_PRIVATE) }
    var show by remember {
        mutableStateOf(
            !prefs.getBoolean(ASKED, false) &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED,
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { show = false }
    if (!show) return
    fun asked() = prefs.edit().putBoolean(ASKED, true).apply()
    AppCard {
        Text("Know when a child asks", fontWeight = FontWeight.SemiBold)
        Text(
            "Novrin Parent can tell you when one of your children asks for something, like more screen time. It checks about every 15 minutes.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button({ asked(); launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }, Modifier.fillMaxWidth().height(52.dp)) { Text("Turn on notifications") }
        TextButton({ asked(); show = false }) { Text("Not now") }
    }
}

private const val ASKED = "asked_notifications"
