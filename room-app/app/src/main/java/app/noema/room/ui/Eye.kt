package app.noema.room.ui

import app.noema.room.ui.botavatars.BotAvatarFace
import app.noema.room.ui.botavatars.BotAvatarState
import app.noema.room.ui.botavatars.BotAvatarType
import app.noema.room.ui.botavatars.BotAvatar
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import app.noema.room.MonitorService
import app.noema.room.MonitorState
import app.noema.room.vision.VisionPipeline
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/*
 * NOEMA Eye: the room phone, landscape, full-screen camera with the AI drawn on it.
 *
 *  ┌─ left rail ─┐┌────── live camera 4:3 + AI overlay ──────┐┌─ right rail ─┐
 *  │ NOEMA ●     ││  zones · baby brackets · people · hazards ││ ● REWIND 3h  │
 *  │ state shape ││  alert banner (top) · event ticker (bottom)││ floating     │
 *  │ cry/move/   ││                                            ││ toolbar      │
 *  │ breath/pain ││                                            ││              │
 *  └─────────────┘└────────────────────────────────────────────┘└──────────────┘
 *
 * The camera keeps its true 4:3 shape, so the overlay lines up with the video exactly; the
 * leftover width of a wide phone becomes the two rails.
 */

private val Bg = Color(0xFF0B0A09)
private val Panel = Color(0xFF181412)
private val PanelHi = Color(0xFF24201D)
private val Cream = Color(0xFFFFF4E6)
private val Dim = Color(0xFFB9ADA2)
private val Orange = Color(0xFFF28C28)
private val Mint = Color(0xFF5BE49B)
private val Danger = Color(0xFFFF5449)
private val Amber = Color(0xFFFFC14D)
private val Sky = Color(0xFF8CC8FF)

private val EyeScheme = darkColorScheme(
    primary = Orange, onPrimary = Color(0xFF1F1205),
    primaryContainer = Color(0xFF5A3410), onPrimaryContainer = Color(0xFFFFDCC0),
    secondary = Mint, onSecondary = Color(0xFF00391F),
    tertiary = Sky, onTertiary = Color(0xFF00325A),
    error = Danger, onError = Color(0xFF410002),
    background = Bg, onBackground = Cream, surface = Panel, onSurface = Cream,
    surfaceContainer = Panel, surfaceContainerHigh = PanelHi, surfaceContainerHighest = Color(0xFF2E2925),
    onSurfaceVariant = Dim, outline = Color(0xFF6E625A), outlineVariant = Color(0xFF3A332E),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun EyeTheme(content: @Composable () -> Unit) =
    MaterialExpressiveTheme(colorScheme = EyeScheme, motionScheme = MotionScheme.expressive(), content = content)

/** What the screen should shout about right now (worked out on the phone, instantly). */
private data class LocalAlert(val title: String, val color: Color)

private fun localAlert(s: MonitorState, o: VisionPipeline.Overlay): LocalAlert? = when {
    o.faceCovered -> LocalAlert("Face covered", Danger)
    o.hazards.isNotEmpty() -> LocalAlert("${o.hazards.first().first.replaceFirstChar { it.uppercase() }} near ${s.babyName}", Danger)
    o.dangerZoneHit != null -> LocalAlert("${s.babyName} is in: ${o.dangerZoneHit}", Danger)
    s.crying -> LocalAlert("${s.babyName} is crying", Orange)
    s.cameraBlocked -> LocalAlert("Camera blocked", Amber)
    else -> null
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)
@Composable
fun EyeScreen(onDim: (Float?) -> Unit, onSetup: () -> Unit, onUnpair: () -> Unit) {
    val state by MonitorService.state.collectAsState()
    val overlay by VisionPipeline.overlay.collectAsState()
    var dim by remember { mutableStateOf(false) }
    var editingZones by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(dim, state.nightLight) {
        onDim(if (state.nightLight) state.nightLightBrightness.coerceIn(0.05f, 1f) else if (dim) 0.01f else null)
    }
    if (state.nightLight) {
        Box(Modifier.fillMaxSize().background(Color(0xFFFFB347)).clickable {
            MonitorService.localCommand(JSONObject().put("action", "night_light").put("on", false))
        })
        return
    }
    if (dim) {
        Box(Modifier.fillMaxSize().background(Color.Black).clickable { dim = false }, contentAlignment = Alignment.BottomCenter) {
            Text("NOEMA is watching · tap to wake", color = Color(0xFF3A3A3A), modifier = Modifier.padding(20.dp))
        }
        return
    }

    val alert = localAlert(state, overlay)
    Box(Modifier.fillMaxSize().background(Bg)) {
        Row(Modifier.fillMaxSize()) {
            LeftRail(state, overlay, Modifier.width(224.dp).fillMaxHeight())
            // The camera keeps its 4:3 shape (so the AI drawings line up) and fills the space between the rails.
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                Box(Modifier.aspectRatio(4f / 3f).clip(RoundedCornerShape(20.dp)).background(Color.Black)) {
                    CameraPreview(running = state.running)
                    if (editingZones) ZoneEditor(state) { editingZones = false }
                    else AiOverlay(state, overlay, Modifier.fillMaxSize())
                    if (!editingZones) CameraHud(state, Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(12.dp))
                    AlertBanner(alert, Modifier.align(Alignment.TopCenter).padding(top = 58.dp))
                    if (!editingZones) EventTicker(state.recent, Modifier.align(Alignment.BottomStart).padding(12.dp))
                }
            }
            RightRail(state, editingZones,
                onZones = { editingZones = !editingZones },
                onSheet = { sheet = it }, Modifier.width(92.dp).fillMaxHeight())
        }
        AlertGlow(alert?.color)
    }
    when (sheet) {
        "privacy" -> ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = Panel,
            sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) { PrivacySheet(state) }
        "more" -> ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = Panel,
            sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            MoreSheet(state, onDim = { sheet = null; dim = true }, onSetup = onSetup, onUnpair = onUnpair)
        }
    }
}

// ------------------------------------------------------------------ camera + overlay

@Composable
private fun CameraPreview(running: Boolean) {
    var view by remember { mutableStateOf<PreviewView?>(null) }
    AndroidView(
        factory = { ctx ->
            PreviewView(ctx).apply {
                scaleType = PreviewView.ScaleType.FIT_CENTER
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            }.also { view = it }
        },
        modifier = Modifier.fillMaxSize().semantics { contentDescription = "Live camera" },
    )
    // (Re)attach whenever the monitor (re)starts; detach when this screen goes away.
    DisposableEffect(running, view) {
        val provider = view?.surfaceProvider
        provider?.let { MonitorService.attachPreview(it) }
        onDispose { provider?.let { MonitorService.detachPreview(it) } }
    }
}

@Composable
private fun AiOverlay(state: MonitorState, o: VisionPipeline.Overlay, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse), label = "p")
    val rpm = o.breathingRpm ?: 30.0
    val breath by rememberInfiniteTransition(label = "breath").animateFloat(
        0f, 1f, infiniteRepeatable(tween((60_000 / rpm / 2).toInt().coerceIn(300, 2000), easing = LinearEasing),
            RepeatMode.Reverse), label = "b")
    val babyColor = when {
        o.faceCovered -> Danger
        state.crying -> Orange
        o.sleep == "asleep" -> Mint
        else -> Orange
    }
    val babyLabel = "${state.babyName} · " + when {
        state.crying -> "Crying"
        o.sleep == "asleep" -> "Asleep"
        o.sleep == "stirring" -> "Stirring"
        else -> "Awake"
    }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        fun r(n: android.graphics.RectF) = Rect(n.left * w, n.top * h, n.right * w, n.bottom * h)
        fun label(text: String, at: Offset, color: Color, onDark: Boolean = true) {
            val layout = measurer.measure(text, TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold,
                color = if (onDark) Color(0xFF14110F) else Cream))
            val pad = 8.dp.toPx()
            val tl = Offset(at.x.coerceIn(0f, w - layout.size.width - pad * 2), (at.y - layout.size.height - pad).coerceAtLeast(0f))
            drawRoundRect(color, tl, Size(layout.size.width + pad * 2, layout.size.height + pad * 0.8f), CornerRadius(50f))
            drawText(layout, topLeft = Offset(tl.x + pad, tl.y + pad * 0.4f))
        }

        // Zones: cot (green, dashed) and danger (red, filled), drawn on the room itself.
        for (z in state.zones) {
            val path = Path().apply {
                z.xs.indices.forEach { i -> if (i == 0) moveTo((z.xs[i] * w).toFloat(), (z.ys[i] * h).toFloat()) else lineTo((z.xs[i] * w).toFloat(), (z.ys[i] * h).toFloat()) }
                close()
            }
            val danger = z.kind == "danger"
            val c = if (danger) Danger else Mint
            val hit = danger && o.dangerZoneHit == z.name
            drawPath(path, c.copy(alpha = if (hit) 0.18f + 0.22f * pulse else if (danger) 0.14f else 0.08f))
            drawPath(path, c, style = Stroke(width = if (hit) 5.dp.toPx() else 3.dp.toPx(), cap = StrokeCap.Round,
                pathEffect = if (danger) null else PathEffect.dashPathEffect(floatArrayOf(18f, 12f))))
            label(z.name.uppercase(), Offset((z.xs.minOrNull() ?: 0.0).toFloat() * w, (z.ys.minOrNull() ?: 0.0).toFloat() * h + 4.dp.toPx()), c)
        }
        // Adults: thin sky-blue frames.
        for (a in o.adults) {
            val rr = r(a)
            drawRoundRect(Sky, rr.topLeft, rr.size, CornerRadius(14.dp.toPx()), style = Stroke(2.dp.toPx()))
            label("Adult", rr.topLeft, Sky)
        }
        // Hazards: pulsing red frames.
        for ((name, box) in o.hazards) {
            val rr = r(box)
            drawRoundRect(Danger.copy(alpha = 0.25f * pulse), rr.topLeft, rr.size, CornerRadius(10.dp.toPx()))
            drawRoundRect(Danger, rr.topLeft, rr.size, CornerRadius(10.dp.toPx()), style = Stroke(3.dp.toPx() + 3.dp.toPx() * pulse))
            label(name.uppercase(), rr.topLeft, Danger)
        }
        // The baby: corner brackets, a name tag, and a breathing pulse on the chest while asleep.
        o.baby?.let { b ->
            val rr = r(b)
            brackets(rr, babyColor, 5.dp.toPx(), minOf(rr.width, rr.height) * 0.22f)
            label(babyLabel, Offset(rr.left, rr.top - 6.dp.toPx()), babyColor)
            o.chest?.let { c ->
                val cr = r(c)
                val grow = 0.85f + 0.3f * breath
                drawOval(Mint.copy(alpha = 0.18f + 0.15f * breath), Offset(cr.center.x - cr.width * grow / 2, cr.center.y - cr.height * grow / 2),
                    Size(cr.width * grow, cr.height * grow))
                drawOval(Mint, Offset(cr.center.x - cr.width * grow / 2, cr.center.y - cr.height * grow / 2),
                    Size(cr.width * grow, cr.height * grow), style = Stroke(2.dp.toPx()))
                o.breathingRpm?.let { label("${it.toInt()} breaths/min", Offset(cr.left, cr.bottom + 34.dp.toPx()), Mint) }
            }
        }
        if (o.faceCovered) drawRect(Danger.copy(alpha = 0.18f + 0.12f * pulse))
    }
    if (o.blocked) Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Filled.VideocamOff, null, tint = Amber, modifier = Modifier.size(56.dp))
            Text("Camera blocked", color = Cream, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
}

private fun DrawScope.brackets(r: Rect, color: Color, stroke: Float, len: Float) {
    val s = Stroke(stroke, cap = StrokeCap.Round)
    fun corner(x: Float, y: Float, dx: Float, dy: Float) {
        drawPath(Path().apply { moveTo(x, y + dy * len); lineTo(x, y); lineTo(x + dx * len, y) }, color, style = s)
    }
    corner(r.left, r.top, 1f, 1f); corner(r.right, r.top, -1f, 1f)
    corner(r.left, r.bottom, 1f, -1f); corner(r.right, r.bottom, -1f, -1f)
    drawRoundRect(color.copy(alpha = 0.08f), r.topLeft, r.size, CornerRadius(18f))
}

@Composable
private fun AlertBanner(alert: LocalAlert?, modifier: Modifier) {
    AnimatedVisibility(alert != null, modifier,
        enter = slideInVertically { -it } + fadeIn(), exit = slideOutVertically { -it } + fadeOut()) {
        val a = alert ?: return@AnimatedVisibility
        Text(a.title, color = Color(0xFF14110F), fontSize = 22.sp, fontWeight = FontWeight.ExtraBold,
            modifier = Modifier.clip(CircleShape).background(a.color).padding(horizontal = 26.dp, vertical = 10.dp))
    }
}

@Composable
private fun AlertGlow(color: Color?) {
    if (color == null) return
    val pulse by rememberInfiniteTransition(label = "glow").animateFloat(
        0.25f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "g")
    Box(Modifier.fillMaxSize().border(10.dp, color.copy(alpha = pulse), RoundedCornerShape(0.dp)))
}

private val HOUSEKEEPING = listOf("updated", "settings", "synced", "connected", "zones", "outbox", "uploaded")

@Composable
private fun EventTicker(recent: List<String>, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Only what happened in the room: skip housekeeping lines (settings synced, zones loaded...).
        recent.filterNot { l -> HOUSEKEEPING.any { l.contains(it, ignoreCase = true) } }.take(2).reversed().forEach { line ->
            AnimatedContent(line, transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith fadeOut() }, label = "tick") { l ->
                val (time, text) = l.split("  ", limit = 2).let { if (it.size == 2) it[0] to it[1] else "" to l }
                Row(Modifier.clip(CircleShape).background(Color(0xB314110F)).padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(time, color = Orange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(8.dp))
                    Text(text, color = Cream, fontSize = 13.sp, maxLines = 1)
                }
            }
        }
    }
}

// ------------------------------------------------------------------ left rail: state + live meters

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LeftRail(s: MonitorState, o: VisionPipeline.Overlay, modifier: Modifier) {
    val (title, _, color) = when {
        !s.running -> Triple("Starting", MaterialShapes.Circle, Dim)
        o.blocked -> Triple("Can't see", MaterialShapes.Square, Amber)
        s.crying -> Triple("Crying", MaterialShapes.SoftBurst, Orange)
        o.baby == null -> Triple("Watching", MaterialShapes.Cookie9Sided, Sky)
        o.sleep == "asleep" -> Triple("Asleep", MaterialShapes.Cookie12Sided, Mint)
        else -> Triple("Awake", MaterialShapes.Sunny, Orange)
    }
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("NOEMA", color = Orange, fontSize = 22.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (s.connected) Mint else Amber)
                .semantics { contentDescription = if (s.connected) "Connected" else "Connecting" })
        }
        // The NOEMA mascot shows the baby's state; tap it for a short note about what the camera is doing.
        val (mascot, mood, lines) = when (title) {
            "Starting" -> Triple(BotAvatarType.PEBBLE, BotAvatarState.WORKING, listOf("Warming up the camera and on-device AI."))
            "Can't see" -> Triple(BotAvatarType.SQUARE, BotAvatarState.DEFAULT, listOf("Something is covering my view. Clear the lens?"))
            "Crying" -> Triple(BotAvatarType.PUDDLE, BotAvatarState.WORKING, listOf("I hear crying. If it keeps up, I'll tell the family."))
            "Watching" -> Triple(BotAvatarType.DROP, BotAvatarState.DEFAULT, listOf("Watching the cot for the baby."))
            "Asleep" -> Triple(BotAvatarType.CLOUD, BotAvatarState.SLEEPING, listOf("Shh… steady breathing, calm room."))
            else -> Triple(BotAvatarType.CLOVER, BotAvatarState.DEFAULT, listOf("Awake! I'm keeping an eye on the danger zones."))
        }
        var note by remember { mutableStateOf<String?>(null) }
        var taps by remember { mutableStateOf(0) }
        LaunchedEffect(note, taps) { if (note != null) { kotlinx.coroutines.delay(3500); note = null } }
        Row(verticalAlignment = Alignment.CenterVertically) {
            BotAvatar(type = mascot, state = mood, size = 60.dp, color = color, face = BotAvatarFace.MOUTH,
                contentDescriptionText = "NOEMA mascot: $title", onTap = {
                    val all = lines + "Video stays on this phone. Only events go to the family."
                    note = all[taps % all.size]; taps++
                })
            Spacer(Modifier.width(10.dp))
            AnimatedContent(title, label = "state") { t ->
                Text(t, color = Cream, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false)
            }
        }
        AnimatedVisibility(note != null) {
            Text(note.orEmpty(), color = Color(0xFF14110F), fontSize = 13.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(Cream).padding(horizontal = 12.dp, vertical = 8.dp))
        }
        Meter("Cry", s.cryLevel, Orange)
        Meter("Movement", o.motion * 3f, Sky)
        Row(verticalAlignment = Alignment.CenterVertically) {
            val pain = (s.painScore ?: 0.0).toFloat()
            Box(contentAlignment = Alignment.Center) {
                CircularWavyProgressIndicator(progress = { (pain / 10f).coerceIn(0f, 1f) }, modifier = Modifier.size(54.dp),
                    color = if (pain >= 5) Danger else Mint, trackColor = PanelHi)
                Text(if (s.painScore == null) "–" else pain.toInt().toString(), color = Cream, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("Comfort", color = Dim, fontSize = 12.sp)
                Text(o.breathingRpm?.let { "${it.toInt()} breaths/min" } ?: "Breathing", color = Cream, fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Meter(label: String, value: Float, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, color = Dim, fontSize = 12.sp)
        LinearWavyProgressIndicator(progress = { value.coerceIn(0.02f, 1f) }, modifier = Modifier.fillMaxWidth().height(14.dp),
            color = color, trackColor = PanelHi)
    }
}

/** A Material shape that morphs smoothly into the next one when the baby's state changes. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MorphingShape(target: RoundedPolygon, color: Color, modifier: Modifier, content: @Composable () -> Unit) {
    var from by remember { mutableStateOf(target) }
    var to by remember { mutableStateOf(target) }
    val progress = remember { Animatable(1f) }
    val spec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(target) {
        if (target === to) return@LaunchedEffect
        from = to; to = target
        progress.snapTo(0f)
        progress.animateTo(1f, spec)
    }
    val morph = remember(from, to) { Morph(from, to) }
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val path = morph.toPath(progress.value)  // MaterialShapes are normalised to a 1x1 box
            scale(size.width, size.height, pivot = Offset.Zero) { drawPath(path, color) }
        }
        content()
    }
}

// ------------------------------------------------------------------ right rail: rewind + toolbar

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RightRail(s: MonitorState, editing: Boolean, onZones: () -> Unit, onSheet: (String) -> Unit, modifier: Modifier) {
    Column(modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        VerticalFloatingToolbar(expanded = true, colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = PanelHi)) {
            FilledIconToggleButton(checked = editing, onCheckedChange = { onZones() }) { Icon(Icons.Filled.Crop, "Draw zones") }
            IconButton(onClick = { MonitorService.localCommand(JSONObject().put("action", "night_light").put("on", true).put("brightness", 0.3)) }) {
                Icon(Icons.Filled.LightMode, "Night light")
            }
            IconButton(onClick = {
                MonitorService.localCommand(if (s.playing != null) JSONObject().put("action", "stop_sound")
                else JSONObject().put("action", "play_sound").put("sound", "lullaby").put("duration_s", 300))
            }) { Icon(if (s.playing != null) Icons.Filled.StopCircle else Icons.Filled.MusicNote, if (s.playing != null) "Stop sound" else "Play lullaby") }
            IconButton(onClick = { onSheet("privacy") }) { Icon(Icons.Filled.Shield, "Privacy") }
            IconButton(onClick = { onSheet("more") }) { Icon(Icons.Filled.MoreHoriz, "More") }
        }
    }
}

/** Status chips over the camera: on-device AI with its frame rate (left), Rewind buffer and live viewers (right). */
@Composable
private fun CameraHud(s: MonitorState, modifier: Modifier) {
    var lastFrames by remember { mutableLongStateOf(MonitorService.framesAnalysed()) }
    var fps by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(2000)
            val now = MonitorService.framesAnalysed()
            fps = ((now - lastFrames) / 2).toInt().coerceAtLeast(0)
            lastFrames = now
        }
    }
    val pulse by rememberInfiniteTransition(label = "rec").animateFloat(0.3f, 1f,
        infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "r")
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.clip(CircleShape).background(Color(0xB014110F)).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Mint))
            Spacer(Modifier.width(6.dp))
            Text("ON-DEVICE AI · $fps fps", color = Mint, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        }
        Spacer(Modifier.weight(1f))
        if (s.liveViewers) {
            Text("LIVE", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Black,
                modifier = Modifier.clip(CircleShape).background(Danger).padding(horizontal = 10.dp, vertical = 6.dp))
            Spacer(Modifier.width(8.dp))
        }
        Row(Modifier.clip(CircleShape).background(Color(0xB014110F)).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(Danger.copy(alpha = pulse)))
            Spacer(Modifier.width(6.dp))
            val m = s.rewindMinutes.toInt()
            Text("REWIND ${if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"}", color = Cream, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

// ------------------------------------------------------------------ zone drawing on the camera

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ZoneEditor(s: MonitorState, onDone: () -> Unit) {
    val points = remember { mutableStateListOf<Offset>() }  // normalised 0..1
    var kind by remember { mutableStateOf("cot") }
    val zones = remember { mutableStateListOf<VisionPipeline.Zone>().apply { addAll(s.zones) } }
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
            detectTapGestures { p -> points += Offset(p.x / size.width, p.y / size.height) }
        }) {
            val w = size.width
            val h = size.height
            drawRect(Color(0x33000000))
            for (z in zones) {
                val path = Path().apply {
                    z.xs.indices.forEach { i -> if (i == 0) moveTo((z.xs[i] * w).toFloat(), (z.ys[i] * h).toFloat()) else lineTo((z.xs[i] * w).toFloat(), (z.ys[i] * h).toFloat()) }
                    close()
                }
                val c = if (z.kind == "danger") Danger else Mint
                drawPath(path, c.copy(alpha = 0.18f)); drawPath(path, c, style = Stroke(3.dp.toPx()))
            }
            val c = if (kind == "danger") Danger else Mint
            if (points.size >= 2) drawPath(Path().apply {
                points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x * w, p.y * h) else lineTo(p.x * w, p.y * h) }
                if (points.size >= 3) close()
            }, c, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
            points.forEach { drawCircle(c, 9.dp.toPx(), Offset(it.x * w, it.y * h)) }
        }
        Text("Tap the corners of an area", color = Cream, fontSize = 16.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopCenter).padding(12.dp).clip(CircleShape).background(Color(0xB314110F))
                .padding(horizontal = 16.dp, vertical = 8.dp))
        Row(Modifier.align(Alignment.BottomCenter).padding(12.dp).clip(RoundedCornerShape(28.dp)).background(PanelHi).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            ToggleButton(checked = kind == "cot", onCheckedChange = { kind = "cot" }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) { Text("Cot") }
            ToggleButton(checked = kind == "danger", onCheckedChange = { kind = "danger" }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) { Text("Danger") }
            IconButton(onClick = { if (points.isNotEmpty()) points.removeAt(points.lastIndex) }) {
                Icon(Icons.AutoMirrored.Filled.Undo, "Undo", tint = Cream) }
            OutlinedButton(onClick = {
                if (points.size >= 3) {
                    val n = zones.count { it.kind == kind } + 1
                    zones += VisionPipeline.Zone(UUID.randomUUID().toString().take(8),
                        if (kind == "cot") "Cot" else if (n == 1) "Danger zone" else "Danger zone $n", kind,
                        points.map { it.x.toDouble() }.toDoubleArray(), points.map { it.y.toDouble() }.toDoubleArray())
                    points.clear()
                }
            }, enabled = points.size >= 3, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) { Text("Add") }
            IconButton(onClick = { zones.clear(); points.clear() }) { Icon(Icons.Filled.DeleteSweep, "Clear all", tint = Cream) }
            Button(onClick = {
                val arr = JSONArray()
                zones.forEach { z ->
                    arr.put(JSONObject().put("zone_id", z.id).put("name", z.name).put("kind", z.kind).put("polygon",
                        JSONArray().apply { z.xs.indices.forEach { i -> put(JSONObject().put("x", z.xs[i]).put("y", z.ys[i])) } }))
                }
                MonitorService.saveZones(arr)
                onDone()
            }, colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Color(0xFF14110F)), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)) {
                Text("Save", fontWeight = FontWeight.Bold) }
            IconButton(onClick = onDone) { Icon(Icons.Filled.Close, "Cancel", tint = Cream) }
        }
    }
}

// ------------------------------------------------------------------ sheets

@Composable
private fun PrivacySheet(s: MonitorState) {
    // The service refreshes its counters every 30 s; while this sheet is open, refresh them every second.
    LaunchedEffect(Unit) { while (true) { MonitorService.refreshCountersNow(); kotlinx.coroutines.delay(1000) } }
    fun kb(b: Long) = if (b < 1024 * 1024) "${b / 1024} KB" else "${"%.1f".format(b / 1048576.0)} MB"
    Text("Analysed here. Never streamed to the cloud.", color = Cream, fontSize = 20.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 24.dp))
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Stat("%,d".format(s.framesAnalysed), "frames analysed on this phone", Mint, Modifier.weight(1f))
        Stat(kb(s.eventBytesSent), "event data sent", Sky, Modifier.weight(1f))
        Stat(kb(s.videoBytesUploaded + s.imageBytesUploaded), "alert clips and photos sent", Amber, Modifier.weight(1f))
        Stat("${s.rewindMinutes.toInt()} min", "Rewind kept on this phone", Orange, Modifier.weight(1f))
    }
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun Stat(value: String, label: String, color: Color, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(24.dp)).background(PanelHi).padding(16.dp)) {
        Text(value, color = color, fontSize = 30.sp, fontWeight = FontWeight.Black)
        Text(label, color = Dim, fontSize = 13.sp)
    }
}

@Composable
private fun MoreSheet(s: MonitorState, onDim: () -> Unit, onSetup: () -> Unit, onUnpair: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var name by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp).verticalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Caregivers", color = Orange, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            if (s.caregivers.isEmpty()) Text("No one yet", color = Dim)
            s.caregivers.forEach { n ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(n, color = Cream, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { MonitorService.forget(n) }) { Text("Remove") }
                }
            }
            if (s.enrolling != null) Text("${s.enrolling}: look at this phone…", color = Orange)
            else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(1f))
                Button(onClick = { MonitorService.enroll(name); name = "" }, enabled = name.isNotBlank()) { Text("Add face") }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("This phone", color = Orange, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Button(onClick = onDim, modifier = Modifier.fillMaxWidth()) { Text("Dim screen (keeps watching)") }
            OutlinedButton(onClick = { if (s.running) MonitorService.stop(ctx) else MonitorService.start(ctx) }, modifier = Modifier.fillMaxWidth()) {
                Text(if (s.running) "Stop monitoring" else "Start monitoring")
            }
            OutlinedButton(onClick = onSetup, modifier = Modifier.fillMaxWidth()) { Text("Setup") }
            OutlinedButton(onClick = onUnpair, modifier = Modifier.fillMaxWidth()) { Text("Unpair") }
        }
    }
    Spacer(Modifier.height(24.dp))
}
