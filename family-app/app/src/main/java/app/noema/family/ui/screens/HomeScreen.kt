package app.noema.family.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SentimentVeryDissatisfied
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.data.UiData
import app.noema.family.ui.Cream
import app.noema.family.ui.Ink
import app.noema.family.ui.Muted
import app.noema.family.ui.Navigator
import app.noema.family.ui.Ok
import app.noema.family.ui.Orange
import app.noema.family.ui.Paper
import app.noema.family.ui.Screen
import app.noema.family.ui.components.AlertCard
import app.noema.family.ui.components.BigButton
import app.noema.family.ui.components.Dot
import app.noema.family.ui.components.SecondaryButton
import app.noema.family.ui.components.SectionTitle
import app.noema.family.ui.components.localTime
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(nav: Navigator) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val snackbar = remember { SnackbarHostState() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(ui.babyName, fontWeight = FontWeight.ExtraBold) },
                actions = {
                    val connected = stringResource(if (ui.liveConnected) R.string.connected else R.string.reconnecting)
                    Row(Modifier.semantics(mergeDescendants = true) { contentDescription = connected },
                        verticalAlignment = Alignment.CenterVertically) {
                        Dot(if (ui.liveConnected) Ok else Orange)
                    }
                    IconButton(onClick = { nav.go(Screen.Settings) }, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Cream),
            )
        },
        bottomBar = {
            NavigationBar(containerColor = Paper) {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Filled.Home, null) }, label = { Text(stringResource(R.string.tab_now)) })
                if (ui.can("view_timeline")) NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Filled.Timeline, null) },
                    label = { Text(stringResource(R.string.tab_timeline)) })
                NavigationBarItem(tab == 2, { tab = 2 }, {
                    BadgedBox(badge = { if (ui.openAlerts.isNotEmpty()) Badge { Text("${ui.openAlerts.size}") } }) {
                        Icon(Icons.Filled.Notifications, null)
                    }
                }, label = { Text(stringResource(R.string.tab_alerts)) })
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = Cream,
    ) { pad ->
        val scope = rememberCoroutineScope()
        var refreshing by remember { mutableStateOf(false) }
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { scope.launch { refreshing = true; AppState.refresh(); refreshing = false } },
            modifier = Modifier.padding(pad).fillMaxSize(),
        ) {
            when (tab) {
                0 -> if (ui.role == "caregiver") CaregiverHome(ui) else NowTab(ui, nav, snackbar)
                1 -> TimelineTab(ui)
                else -> AlertsTab(ui, nav)
            }
        }
    }
}

// ------------------------------------------------------------------ Now

@Composable
private fun NowTab(ui: UiData, nav: Navigator, snackbar: SnackbarHostState) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (ui.can("view_readings")) item { StatusCard(ui) }
        items(ui.openAlerts.take(3), key = { it.optString("alert_id") }) { a ->
            AlertCard(a, compact = true) { nav.go(Screen.Clip(it)) }
        }
        if (ui.can("view_care_logs")) item {
            CareTodayCard(ui, onRoutine = { nav.go(Screen.Routine) }, onInsights = { nav.go(Screen.CareInsights) })
        }
        ui.insights?.let { ins ->
            item { app.noema.family.ui.components.NextNapCard(ins) }
            item { app.noema.family.ui.components.TodayVsUsualCard(ins) }
        }
        if (ui.can("view_live")) {
            item { SectionTitle(stringResource(R.string.room_phones)) }
            items(ui.devices, key = { it.optString("id") }) { d -> DeviceCard(d, nav) }
            if (ui.devices.isEmpty()) item { Text(stringResource(R.string.no_room_phone), color = Muted) }
        }
        if (ui.can("send_commands")) {
            item { SectionTitle(stringResource(R.string.soothe)) }
            item { SootheControls(snackbar) }
        }
        if (ui.can("view_timeline")) item {
            SecondaryButton(stringResource(R.string.memories), { nav.go(Screen.Memories) },
                Modifier.fillMaxWidth().padding(top = 16.dp), icon = Icons.Filled.PhotoLibrary)
        }
        if (ui.can("manage_devices")) item {
            SecondaryButton(stringResource(R.string.add_room_phone), { nav.go(Screen.Pair) },
                Modifier.fillMaxWidth().padding(vertical = 16.dp), icon = Icons.Filled.QrCode2)
        }
    }
}

@Composable
private fun StatusCard(ui: UiData) {
    val r = ui.latestReading
    val blocked = r?.optBoolean("camera_blocked") == true
    val (label, icon) = when {
        r == null -> stringResource(R.string.status_waiting) to Icons.Filled.HourglassEmpty
        blocked -> stringResource(R.string.status_blocked) to Icons.Filled.VideocamOff
        ui.crying -> stringResource(R.string.status_crying) to Icons.Filled.SentimentVeryDissatisfied
        r.optString("sleep_state") == "asleep" -> stringResource(R.string.status_asleep) to Icons.Filled.Bedtime
        else -> stringResource(R.string.status_awake) to Icons.Filled.WbSunny
    }
    val adult = (r?.optDouble("adult_present", 0.0) ?: 0.0) >= 0.3
    val detail = buildList {
        ui.babyRoom?.let { add(stringResource(R.string.in_room, it)) }
        if (r != null) add(if (adult) stringResource(R.string.someone_with, ui.babyName) else stringResource(R.string.no_adult))
        r?.optDouble("breathing_rpm")?.takeIf { !it.isNaN() && it > 0 }?.let { add(stringResource(R.string.breathing_rpm, it.toInt())) }
        if (r != null) add(localTime(r.optString("ts")))
    }.joinToString(" · ")
    Card(
        colors = CardDefaults.cardColors(containerColor = Ink),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = Orange, modifier = Modifier.size(48.dp))
            Spacer(Modifier.width(16.dp))
            Column {
                Text(label, color = Cream, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
                if (detail.isNotBlank()) Text(detail, color = Cream, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun DeviceCard(d: JSONObject, nav: Navigator) {
    val hb = d.optJSONObject("last_heartbeat")
    val online = d.optBoolean("online")
    val battery = hb?.optDouble("battery_pct", -1.0)?.takeIf { it >= 0 }?.toInt()
    val title = "${d.optString("name")} · ${d.optString("room")}"
    val status = buildList {
        add(stringResource(if (online) R.string.online else R.string.offline))
        battery?.let { add(stringResource(R.string.battery, it) + if (hb.optBoolean("charging")) " " + stringResource(R.string.charging) else "") }
        hb?.optDouble("rewind_minutes", 0.0)?.takeIf { it > 0 }?.let { add(stringResource(R.string.rewind_minutes, it.toInt())) }
        if (hb?.optString("video_source") == "file") add(stringResource(R.string.demo_video_on))
    }.joinToString(" · ")
    Card(colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Icon(Icons.Filled.PhoneAndroid, contentDescription = null, tint = if (online) Ok else Muted)
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(status, color = Muted)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton(stringResource(R.string.live), { nav.go(Screen.Live(d.optString("id"), title)) },
                    Modifier.weight(1f), icon = Icons.Filled.Videocam, enabled = online)
                SecondaryButton(stringResource(R.string.rewind), { nav.go(Screen.Rewind(d.optString("id"), title)) },
                    Modifier.weight(1f), icon = Icons.Filled.History)
            }
            if (AppState.ui.value.can("manage_devices")) SecondaryButton(stringResource(R.string.zones), {
                nav.go(Screen.Zones(d.optString("id"), title))
            }, Modifier.fillMaxWidth(), icon = Icons.Filled.CropFree, enabled = online)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SootheControls(snackbar: SnackbarHostState) {
    val scope = rememberCoroutineScope()
    var light by rememberSaveable { mutableStateOf(false) }
    val sent = stringResource(R.string.sent)
    val failed = stringResource(R.string.could_not_send)
    fun send(p: JSONObject) = scope.launch {
        val ok = runCatching { AppState.sendCommand(p) }.isSuccess
        snackbar.showSnackbar(if (ok) sent else failed)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SootheButton(stringResource(R.string.lullaby), Icons.Filled.MusicNote) { send(JSONObject().put("action", "play_sound").put("sound", "lullaby")) }
        SootheButton(stringResource(R.string.white_noise), Icons.Filled.Waves) { send(JSONObject().put("action", "play_sound").put("sound", "white_noise")) }
        SootheButton(stringResource(R.string.shush), Icons.Filled.Air) { send(JSONObject().put("action", "play_sound").put("sound", "shush")) }
        SootheButton(stringResource(R.string.stop_sound), Icons.Filled.StopCircle) { send(JSONObject().put("action", "stop_sound")) }
        FilterChip(
            selected = light,
            onClick = {
                light = !light
                send(JSONObject().put("action", "night_light").put("on", light).put("brightness", 0.25))
            },
            label = { Text(stringResource(R.string.night_light)) },
            leadingIcon = { Icon(Icons.Filled.LightMode, null) },
            modifier = Modifier.heightIn(min = 52.dp),
        )
    }
}

@Composable
private fun SootheButton(label: String, icon: ImageVector, onClick: () -> Unit) =
    SecondaryButton(label, onClick, icon = icon)

// ------------------------------------------------------------------ Alerts

@Composable
private fun AlertsTab(ui: UiData, nav: Navigator) {
    if (ui.alerts.isEmpty()) {
        LazyColumn(Modifier.fillMaxSize()) {
            item { Text(stringResource(R.string.no_alerts), Modifier.padding(32.dp), style = MaterialTheme.typography.titleMedium) }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        items(ui.alerts.distinctBy { it.optString("alert_id") }, key = { it.optString("alert_id") }) { a ->
            AlertCard(a) { nav.go(Screen.Clip(it)) }
        }
    }
}
