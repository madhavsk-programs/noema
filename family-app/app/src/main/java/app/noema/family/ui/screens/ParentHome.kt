package app.noema.family.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Vaccines
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SplitButtonDefaults
import androidx.compose.material3.SplitButtonLayout
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.data.UiData
import app.noema.family.ui.Cream
import app.noema.family.ui.Ink
import app.noema.family.ui.Muted
import app.noema.family.ui.Navigator
import app.noema.family.ui.Ok
import app.noema.family.ui.Orange
import app.noema.family.ui.Screen
import app.noema.family.ui.SleepIndigo
import app.noema.family.ui.botavatars.BotAvatarFace
import app.noema.family.ui.botavatars.BotAvatarState
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.AlertCard
import app.noema.family.ui.components.RingColors
import app.noema.family.ui.components.Snapshot
import app.noema.family.ui.components.StatRing
import app.noema.family.ui.components.localTime
import app.noema.family.ui.components.stateLook
import app.noema.family.ui.severityColor
import app.noema.family.ui.severityContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/*
 * The parent's home: the whole story on one screen, no paragraphs.
 *   live camera hero → the baby's state (a morphing shape) + one AI line → today's rings
 *   → next-up chips → open alerts (one line each, details in a sheet) → Talk · Soothe · Log
 */

@Composable
fun ParentHome(ui: UiData, nav: Navigator, listState: androidx.compose.foundation.lazy.LazyListState = androidx.compose.foundation.lazy.rememberLazyListState()) {
    val home = ui.home
    val liveDevice = ui.devices.firstOrNull { it.optBoolean("online") } ?: ui.devices.firstOrNull()
    var snapshot by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(home?.optString("snapshot_id")) { home?.optString("snapshot_id")?.takeIf { it.isNotBlank() && it != "null" }?.let { snapshot = it } }
    // Keep the hero fresh: a new snapshot from the room phone every 20 s while this screen is open,
    // and the summary every 30 s (live events refresh it sooner).
    LaunchedEffect(liveDevice?.optString("id"), ui.can("send_commands")) {
        if (liveDevice == null || !ui.can("send_commands")) return@LaunchedEffect
        while (true) {
            runCatching { AppState.sendCommand(JSONObject().put("action", "snapshot"), liveDevice.optString("id")) }
            delay(20_000)
        }
    }
    LaunchedEffect(Unit) {
        AppState.clips.collect { c -> if (c.optString("kind") == "snapshot") snapshot = c.optString("clip_id") }
    }
    LaunchedEffect(Unit) { while (true) { AppState.refreshHome(); delay(30_000) } }

    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp, 4.dp, 16.dp, 96.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { LiveHero(ui, home, snapshot, onOpen = { liveDevice?.let { nav.go(Screen.Live(it.optString("id"), it.optString("room"))) } }) }
        item { StateAndHeadline(home, onAsk = if (ui.can("view_care_logs")) ({ nav.go(Screen.Ask) }) else null) }
        item { QuickActions(ui, nav, liveDevice) }
        if (home != null) item { TodayRings(home) }
        home?.optJSONArray("next")?.takeIf { it.length() > 0 }?.let { arr -> item { NextUp((0 until arr.length()).map { arr.getJSONObject(it) }) } }
        item { AlertsBlock(ui) }
    }
}

// ------------------------------------------------------------------ live hero

@Composable
private fun LiveHero(ui: UiData, home: JSONObject?, snapshot: String?, onOpen: () -> Unit) {
    val state = home?.optJSONObject("state")
    val online = state?.optBoolean("online") == true
    Card(onClick = onOpen, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth().height(230.dp),
        colors = CardDefaults.cardColors(containerColor = Ink)) {
        Box(Modifier.fillMaxSize()) {
            if (snapshot != null) Snapshot(snapshot, stringResource(R.string.photo_of_event), Modifier.fillMaxSize())
            else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF2A211B), Color(0xFF14110F)))),
                contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Videocam, null, tint = Color(0x66FFFFFF), modifier = Modifier.size(56.dp))
            }
            // Scrim so the white text stays readable on any photo.
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x66000000), Color.Transparent, Color(0xAA000000)))))
            Row(Modifier.align(Alignment.TopStart).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                val pulse by rememberInfiniteTransition(label = "live").animateFloat(0.35f, 1f,
                    infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "l")
                Row(Modifier.clip(CircleShape).background(Color(0xCC14110F)).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(if (online) Color(0xFFFF5449).copy(alpha = pulse) else Muted))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (online) R.string.h_live else R.string.offline), color = Color.White,
                        fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
            val room = state?.optString("room")?.takeIf { it.isNotBlank() && it != "null" }
            val adult = if (state?.has("adult_present") == true) stringResource(
                if (state.optBoolean("adult_present")) R.string.h_adult_with else R.string.no_adult) else null
            Text(listOfNotNull(room, adult).joinToString(" · ").ifBlank { ui.babyName }, color = Color.White,
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.align(Alignment.BottomStart).padding(16.dp))
            Text(stringResource(R.string.h_tap_live), color = Color(0xCCFFFFFF), fontSize = 13.sp,
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp))
        }
    }
}

// ------------------------------------------------------------------ state + AI line

@Composable
internal fun StateAndHeadline(home: JSONObject?, onAsk: (() -> Unit)? = null) {
    val st = home?.optJSONObject("state")?.optString("state") ?: "unknown"
    val look = stateLook(st)
    val since = home?.optJSONObject("state")?.optString("since")?.takeIf { it.isNotBlank() && it != "null" }
    val headline = home?.optString("headline")?.takeIf { it.isNotBlank() }
    val (mascotType, mascotState, mascotColor) = when (st) {
        "asleep" -> Triple(BotAvatarType.CLOUD, BotAvatarState.SLEEPING, SleepIndigo)
        "crying" -> Triple(BotAvatarType.PUDDLE, BotAvatarState.WORKING, Color(0xFFD95E38))
        "awake", "stirring" -> Triple(BotAvatarType.CLOVER, BotAvatarState.DEFAULT, Orange)
        else -> Triple(BotAvatarType.PEBBLE, BotAvatarState.DEFAULT, Color(0xFFCBBBA8))
    }
    val quips = remember(st, headline, since) {
        buildList {
            headline?.let { add(it) }
            when (st) {
                "asleep" -> add("Shh… peaceful sleep in the nursery.")
                "crying" -> add("Sounds like baby could use some comfort.")
                "awake", "stirring" -> add("Wide awake and taking in the room.")
                else -> add("Waiting for a clear view from the room phone.")
            }
            since?.let { add("In this state since ${localTime(it)}.") }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics(mergeDescendants = true) {
        liveRegion = LiveRegionMode.Polite }) {
        NoemaMascot(
            type = mascotType,
            messages = quips,
            state = mascotState,
            size = 86.dp,
            color = mascotColor,
            face = BotAvatarFace.MOUTH,
            popupBelow = true,
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            AnimatedContent(st, label = "state") { s ->
                Text(stringResource(when (s) {
                    "asleep" -> R.string.status_asleep; "awake", "stirring" -> R.string.status_awake
                    "crying" -> R.string.status_crying; else -> R.string.h_not_in_view
                }), style = MaterialTheme.typography.displaySmall, color = look.color)
            }
            since?.let { Text(stringResource(R.string.h_since, localTime(it)), color = Muted, style = MaterialTheme.typography.titleMedium) }
        }
    }
    home?.optString("headline")?.takeIf { it.isNotBlank() }?.let { line ->
        Spacer(Modifier.height(10.dp))
        // NOEMA's one-line read of the day; tapping it opens Ask NOEMA.
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.primaryContainer)
            .then(if (onAsk != null) Modifier.clickable(onClickLabel = stringResource(R.string.ask_noema), onClick = onAsk) else Modifier)
            .heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.AutoAwesome, null, tint = Orange)
            Spacer(Modifier.width(10.dp))
            Text(line, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f))
            if (onAsk != null) Text(stringResource(R.string.h_ask), style = MaterialTheme.typography.labelLarge, color = Cream,
                modifier = Modifier.clip(CircleShape).background(Ink).padding(horizontal = 14.dp, vertical = 8.dp))
        }
    }
}

// ------------------------------------------------------------------ today rings

@Composable
internal fun TodayRings(home: JSONObject) {
    val rings = home.optJSONArray("rings") ?: return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        for (i in 0 until rings.length()) {
            val r = rings.getJSONObject(i)
            val key = r.optString("key")
            val v = r.optDouble("value", 0.0)
            val t = r.optDouble("target", 1.0).coerceAtLeast(1.0)
            val shown = if (key == "sleep") "%.1f".format(v).removeSuffix(".0") else v.toInt().toString()
            val meds = key == "meds"
            StatRing(if (meds) "${v.toInt()}/${t.toInt()}" else shown + r.optString("unit"),
                stringResource(when (key) { "sleep" -> R.string.h_sleep; "feeds" -> R.string.h_feeds; "diapers" -> R.string.h_diapers
                    else -> R.string.h_meds }), (v / t).toFloat(), RingColors[key] ?: Orange)
        }
    }
}

// ------------------------------------------------------------------ next up

@Composable
private fun NextUp(items: List<JSONObject>) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(items) { n ->
            val (icon, text) = when (n.optString("kind")) {
                "nap" -> Icons.Filled.Bedtime to stringResource(R.string.h_next_nap, localClock(n.optString("time")))
                "bedtime" -> Icons.Filled.Bedtime to stringResource(R.string.h_next_bedtime, localClock(n.optString("time")))
                "dose" -> Icons.Filled.Medication to stringResource(R.string.h_next_dose, n.optString("name"), localClock(n.optString("time")))
                else -> Icons.Filled.Vaccines to stringResource(R.string.h_next_vaccine, n.optString("name"))
            }
            val late = n.optString("status") in setOf("missed", "overdue")
            Row(Modifier.clip(CircleShape).background(if (late) severityContainer("urgent") else MaterialTheme.colorScheme.surfaceContainerHigh)
                .heightIn(min = 48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = if (late) severityColor("urgent") else Muted, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(text, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** "14:05" -> the phone's own time format. */
private fun localClock(hhmm: String): String = runCatching {
    val t = java.time.LocalTime.parse(hhmm)
    t.format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))
}.getOrDefault(hhmm)

// ------------------------------------------------------------------ alerts

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlertsBlock(ui: UiData) {
    val alerts = ui.openAlerts.filter { it.optString("severity") != "info" }.take(3)
    if (ui.me == null) {  // can't reach the server yet: don't claim all is calm
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.reconnecting), style = MaterialTheme.typography.titleMedium)
        }
        return
    }
    if (alerts.isEmpty()) {
        Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.CheckCircle, null, tint = Ok)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.h_all_calm), style = MaterialTheme.typography.titleMedium)
        }
        return
    }
    AlertList(alerts)
}

/** Alerts as compact rows; tapping one opens its full card (why, how sure, feedback) in a sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlertList(alerts: List<JSONObject>) {
    var open by remember { mutableStateOf<JSONObject?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.animateContentSize()) {
        alerts.forEach { a -> AlertPill(a, onDetails = { open = a }) }
    }
    open?.let { a ->
        ModalBottomSheet(onDismissRequest = { open = null }) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { AlertCard(a) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** One alert in one row: what, when, and "On it". Tapping the row opens the details (why, how sure, what to do). */
@Composable
private fun AlertPill(a: JSONObject, onDetails: () -> Unit) {
    val sev = a.optString("severity")
    val acked = a.optString("status") == "acknowledged"
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.extraLarge).background(severityContainer(sev))
        .clickable(onClickLabel = stringResource(R.string.h_why), onClick = onDetails)
        .heightIn(min = 64.dp).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(if (acked) Icons.Filled.CheckCircle else Icons.Filled.Notifications, null, tint = severityColor(sev))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(a.optString("title"), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (acked) stringResource(R.string.someone_is_with_baby) else localTime(a.optString("ts")),
                color = Muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        }
        if (!acked) Button(onClick = { AppState.acknowledge(a.optString("alert_id")) }, modifier = Modifier.heightIn(min = 48.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = severityColor(sev), contentColor = Color.White)) {
            Text(stringResource(R.string.h_on_it), maxLines = 1)
        }
    }
}

// ------------------------------------------------------------------ quick actions

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun QuickActions(ui: UiData, nav: Navigator, liveDevice: JSONObject?) {
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var logging by remember { mutableStateOf(false) }
    fun send(p: JSONObject) = scope.launch { runCatching { AppState.sendCommand(p) } }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (ui.can("view_live") && liveDevice != null) FilledTonalButton(
            onClick = { nav.go(Screen.Live(liveDevice.optString("id"), liveDevice.optString("room"))) },
            modifier = Modifier.weight(1f).heightIn(min = 56.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) {
            Icon(Icons.Filled.RecordVoiceOver, null, Modifier.size(20.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.h_talk), maxLines = 1)
        }
        if (ui.can("send_commands")) Box(Modifier.weight(1.45f)) {
            SplitButtonLayout(
                leadingButton = {
                    SplitButtonDefaults.LeadingButton(onClick = {
                        send(JSONObject().put("action", "play_sound").put("sound", "parent_voice").put("duration_s", 300))
                    }, modifier = Modifier.heightIn(min = 56.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) {
                        Text(stringResource(R.string.soothe), maxLines = 1)
                    }
                },
                trailingButton = {
                    SplitButtonDefaults.TrailingButton(checked = menu, onCheckedChange = { menu = it },
                        modifier = Modifier.heightIn(min = 56.dp)) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.h_more_sounds)) }
                },
            )
            DropdownMenu(menu, { menu = false }) {
                listOf("parent_voice" to R.string.parent_voice, "lullaby" to R.string.lullaby, "white_noise" to R.string.white_noise,
                    "shush" to R.string.shush).forEach { (snd, l) ->
                    DropdownMenuItem(text = { Text(stringResource(l)) }, onClick = {
                        menu = false
                        send(JSONObject().put("action", "play_sound").put("sound", snd).put("duration_s", 300))
                    })
                }
                DropdownMenuItem(text = { Text(stringResource(R.string.stop_sound)) }, onClick = {
                    menu = false; send(JSONObject().put("action", "stop_sound"))
                })
            }
        }
        if (ui.can("write_care_logs")) FilledTonalButton(onClick = { logging = true }, modifier = Modifier.weight(1f).heightIn(min = 56.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp)) {
            Icon(Icons.Filled.EditNote, null, Modifier.size(20.dp)); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.h_log), maxLines = 1)
        }
    }
    if (logging) ModalBottomSheet(onDismissRequest = { logging = false }) {
        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
            Text(stringResource(R.string.log_care), style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(bottom = 12.dp).semantics { heading() })
            CareTiles()
        }
    }
}
