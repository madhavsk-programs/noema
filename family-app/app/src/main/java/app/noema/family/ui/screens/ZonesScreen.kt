package app.noema.family.ui.screens

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.ui.Danger
import app.noema.family.ui.Muted
import app.noema.family.ui.Ok
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.BigButton
import app.noema.family.ui.components.SecondaryButton
import app.noema.family.ui.components.SectionTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Draw danger zones (bed edge, stairs, plug points) and the cot area on a fresh photo from the
 * room phone. Tap the photo to add corners. Presets cover common shapes without drawing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ZonesScreen(deviceId: String, title: String, onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val device = ui.devices.firstOrNull { it.optString("id") == deviceId }
    val zones = remember {
        mutableStateListOf<JSONObject>().apply {
            device?.optJSONArray("zones")?.let { a -> for (i in 0 until a.length()) add(a.getJSONObject(i)) }
        }
    }
    val points = remember { mutableStateListOf<Offset>() }
    var photo by remember { mutableStateOf<ImageBitmap?>(null) }
    var photoAttempt by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var name by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("danger") }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(photoAttempt) {
        loading = true
        val api = AppState.api ?: return@LaunchedEffect
        runCatching { AppState.sendCommand(JSONObject().put("action", "snapshot"), deviceId) }
        val clip = withTimeoutOrNull(20_000) {
            AppState.clips.first { it.optString("kind") == "snapshot" && it.optString("device_id") == deviceId }
        }
        photo = clip?.let { c ->
            runCatching { api.bytes("/v1/babies/${ui.babyId}/clips/${c.optString("clip_id")}/file") }.getOrNull()
                ?.let { b -> withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() } }
        }
        if (photo == null) message = ctx.getString(R.string.zones_no_photo)
        loading = false
    }

    fun addZone(pts: List<Offset>, zoneName: String, zoneKind: String) {
        zones += JSONObject().put("zone_id", "z-" + UUID.randomUUID().toString().take(6)).put("name", zoneName)
            .put("kind", zoneKind).put("polygon", JSONArray(pts.map { JSONObject().put("x", it.x.toDouble()).put("y", it.y.toDouble()) }))
    }

    fun save() = scope.launch {
        val cmd = JSONObject().put("action", "set_zones").put("zones", JSONArray(zones.toList()))
        message = if (runCatching { AppState.sendCommand(cmd, deviceId) }.isSuccess) {
            AppState.refresh()
            ctx.getString(R.string.zones_saved)
        } else ctx.getString(R.string.could_not_send)
    }

    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.zones_title, title), onBack) {
            NoemaMascot(
                type = BotAvatarType.TRIANGLE,
                messages = listOf("Tap the photo to mark safe cot or danger edges.", "Or use a quick preset below."),
                size = 34.dp,
            )
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.zones_help), style = MaterialTheme.typography.bodyLarge)
            Box(Modifier.fillMaxWidth().aspectRatio(photo?.let { it.width.toFloat() / it.height } ?: (4f / 3f))
                .background(Color.Black), contentAlignment = Alignment.Center) {
                photo?.let { img ->
                    Image(img, contentDescription = stringResource(R.string.zones_photo_description), modifier = Modifier.fillMaxSize())
                    Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
                        detectTapGestures { o -> points += Offset(o.x / size.width, o.y / size.height) }
                    }) {
                        fun path(pts: List<Offset>) = Path().apply {
                            pts.forEachIndexed { i, p -> if (i == 0) moveTo(p.x * size.width, p.y * size.height) else lineTo(p.x * size.width, p.y * size.height) }
                            close()
                        }
                        zones.forEach { z ->
                            val a = z.optJSONArray("polygon") ?: return@forEach
                            val pts = (0 until a.length()).map { Offset(a.getJSONObject(it).optDouble("x").toFloat(), a.getJSONObject(it).optDouble("y").toFloat()) }
                            val c = if (z.optString("kind") == "danger") Danger else Ok
                            drawPath(path(pts), c.copy(alpha = 0.25f))
                            drawPath(path(pts), c, style = Stroke(4f))
                        }
                        if (points.isNotEmpty()) {
                            drawPath(path(points), Color(0xFFF28C28), style = Stroke(5f))
                            points.forEach { drawCircle(Color(0xFFF28C28), 10f, Offset(it.x * size.width, it.y * size.height)) }
                        }
                    }
                }
                if (loading) CircularProgressIndicator(color = Color.White,
                    modifier = Modifier.semantics { contentDescription = ctx.getString(R.string.zones_loading_photo) })
            }
            Text(stringResource(R.string.zones_corners, points.size), color = Muted,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })

            OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.zone_name)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(kind == "danger", { kind = "danger" }, { Text(stringResource(R.string.zone_danger)) }, Modifier.heightIn(min = 48.dp))
                FilterChip(kind == "cot", { kind = "cot" }, { Text(stringResource(R.string.zone_cot)) }, Modifier.heightIn(min = 48.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(stringResource(R.string.zone_undo), { if (points.isNotEmpty()) points.removeAt(points.lastIndex) },
                    Modifier.weight(1f), enabled = points.isNotEmpty())
                BigButton(stringResource(R.string.zone_add), {
                    addZone(points.toList(), name.ifBlank { ctx.getString(if (kind == "cot") R.string.zone_cot else R.string.zone_danger) }, kind)
                    points.clear(); name = ""
                }, Modifier.weight(1f), enabled = points.size >= 3)
            }

            SectionTitle(stringResource(R.string.zone_presets))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val presets = listOf(
                    R.string.preset_left_edge to listOf(Offset(0f, 0f), Offset(0.2f, 0f), Offset(0.2f, 1f), Offset(0f, 1f)),
                    R.string.preset_right_edge to listOf(Offset(0.8f, 0f), Offset(1f, 0f), Offset(1f, 1f), Offset(0.8f, 1f)),
                    R.string.preset_bottom_edge to listOf(Offset(0f, 0.8f), Offset(1f, 0.8f), Offset(1f, 1f), Offset(0f, 1f)),
                    R.string.preset_cot_middle to listOf(Offset(0.2f, 0.2f), Offset(0.8f, 0.2f), Offset(0.8f, 0.85f), Offset(0.2f, 0.85f)),
                )
                presets.forEach { (label, pts) ->
                    val text = stringResource(label)
                    SecondaryButton(text, { addZone(pts, text, if (label == R.string.preset_cot_middle) "cot" else "danger") })
                }
            }

            SectionTitle(stringResource(R.string.zones_current))
            if (zones.isEmpty()) Text(stringResource(R.string.zones_none), color = Muted)
            zones.toList().forEach { z ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                    Text("${z.optString("name")} · ${stringResource(if (z.optString("kind") == "cot") R.string.zone_cot else R.string.zone_danger)}",
                        style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    SecondaryButton(stringResource(R.string.remove), { zones.remove(z) })
                }
            }
            message?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            SecondaryButton(stringResource(R.string.zones_new_photo), { photoAttempt++ }, Modifier.fillMaxWidth())
            BigButton(stringResource(R.string.zones_save), { save() }, Modifier.fillMaxWidth())
        }
    }
}

/** Smiles and special moments the room phone saved (only if photos are allowed). */
@Composable
fun MemoriesScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    var memories by remember { mutableStateOf<List<JSONObject>?>(null) }
    LaunchedEffect(Unit) {
        memories = runCatching { AppState.api!!.clips(ui.babyId, kind = "memory", hoursBack = 24 * 90) }.getOrDefault(emptyList())
            .sortedByDescending { it.optString("start") }
    }
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.memories), onBack) {
            NoemaMascot(
                type = BotAvatarType.STAR,
                messages = listOf("Little smiles and moments saved from the nursery.", "Newest memories appear at the top."),
                size = 34.dp,
            )
        }
        val list = memories
        when {
            list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Text(stringResource(R.string.memories_none), Modifier.padding(24.dp), style = MaterialTheme.typography.bodyLarge)
            else -> Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                list.forEach { m ->
                    Text(app.noema.family.ui.components.localTime(m.optString("start")), style = MaterialTheme.typography.titleMedium)
                    app.noema.family.ui.components.Snapshot(m.optString("clip_id"), stringResource(R.string.memory_photo, ui.babyName),
                        Modifier.fillMaxWidth().heightIn(max = 320.dp))
                }
            }
        }
    }
}
