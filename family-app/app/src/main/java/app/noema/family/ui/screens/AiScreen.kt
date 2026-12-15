package app.noema.family.ui.screens

import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.data.UiData
import app.noema.family.push.NaturalVoice
import app.noema.family.ui.Ink
import app.noema.family.ui.Muted
import app.noema.family.ui.Navigator
import app.noema.family.ui.Ok
import app.noema.family.ui.Orange
import app.noema.family.ui.Paper
import app.noema.family.ui.Screen
import app.noema.family.ui.botavatars.BotAvatarFace
import app.noema.family.ui.botavatars.BotAvatarState
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.SecondaryButton
import kotlinx.coroutines.launch

/** One line of the AI conversation; `source` says who wrote an answer (gemini, reasoner or template). */
data class AiMessage(val mine: Boolean, val text: String, val source: String? = null)

/** The conversation lives here, so it survives switching tabs. */
object AiChat {
    val messages = mutableStateListOf<AiMessage>()
}

/**
 * The AI tab: Gemini answers questions from this baby's records (checked by NOEMA's guard, with built-in replies as
 * the fallback), ElevenLabs reads them aloud (the phone's voice otherwise), and the other AI tools are one tap away.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiTab(ui: UiData, nav: Navigator) {
    val scope = rememberCoroutineScope()
    val chat = AiChat.messages
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var speak by remember { mutableStateOf(AppState.session.aiSpeak) }
    val list = rememberLazyListState()
    fun ask(q: String) {
        if (q.isBlank() || busy) return
        chat += AiMessage(true, q.trim())
        input = ""
        busy = true
        scope.launch {
            val r = runCatching { AppState.api!!.ask(ui.babyId, q.trim(), AppState.lang, assistant = true) }
            val msg = r.fold({ AiMessage(false, it.optString("answer"), it.optString("source")) },
                { AiMessage(false, it.message ?: "?", "error") })
            chat += msg
            busy = false
            if (speak && msg.source != "error") NaturalVoice.say(msg.text)
            list.animateScrollToItem(list.layoutInfo.totalItemsCount)
        }
    }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(::ask)
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), state = list,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                AiHeader(ui, busy, speak) { speak = !speak; AppState.session.aiSpeak = speak; if (!speak) NaturalVoice.stop() }
            }
            if (ui.can("send_commands")) item { VoiceStudioCard { nav.go(Screen.ParentVoice) } }
            item { GeminiDeepCard(ui) }
            item { AiTools(ui, nav) }
            if (chat.isEmpty()) item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(R.string.q_now, R.string.q_last_feed, R.string.q_sleep, R.string.q_crying, R.string.q_medicine, R.string.q_next_nap)
                        .forEach { id -> val q = stringResource(id, ui.babyName); SecondaryButton(q, { ask(q) }) }
                }
            }
            items(chat) { m -> Bubble(m) }
            if (busy) item { CircularProgressIndicator(Modifier.padding(8.dp)) }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(input, { input = it }, placeholder = { Text(stringResource(R.string.ask_placeholder)) },
                modifier = Modifier.weight(1f), singleLine = true, shape = RoundedCornerShape(28.dp))
            IconButton(onClick = {
                speech.launch(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, mapOf("hi" to "hi-IN", "ta" to "ta-IN").getOrDefault(AppState.lang, "en-IN")))
            }, modifier = Modifier.size(56.dp)) { Icon(Icons.Filled.Mic, stringResource(R.string.speak_question)) }
            IconButton(onClick = { ask(input) }, enabled = input.isNotBlank() && !busy, modifier = Modifier.size(56.dp)) {
                Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.send))
            }
        }
    }
}

/** Mascot, title, which services are on, and the read-aloud switch. */
@Composable
private fun AiHeader(ui: UiData, busy: Boolean, speak: Boolean, onSpeak: () -> Unit) {
    val gemini = ui.voice?.optBoolean("gemini") == true
    val eleven = ui.voice?.optBoolean("elevenlabs") == true
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            NoemaMascot(
                type = BotAvatarType.CLOVER,
                messages = listOfNotNull(
                    if (busy) stringResource(R.string.mq_reasoner_3, ui.babyName) else stringResource(R.string.mq_reasoner_4, ui.babyName),
                    stringResource(R.string.mq_reasoner_5),
                    if (!gemini) stringResource(R.string.mq_ai_gemini_off) else null,
                    if (!eleven) stringResource(R.string.mq_ai_eleven_off) else null,
                ),
                state = if (busy) BotAvatarState.WORKING else BotAvatarState.DEFAULT,
                size = 60.dp, color = Orange, face = BotAvatarFace.MOUTH,
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ai_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.weight(1f))
                    IconButton(onClick = onSpeak, modifier = Modifier.size(48.dp)) {
                        Icon(if (speak) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                            stringResource(if (speak) R.string.ai_speak_off else R.string.ai_speak_on),
                            tint = if (speak) Orange else MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ServiceChip(stringResource(R.string.ai_gemini), gemini)
                    ServiceChip(stringResource(R.string.ai_elevenlabs), eleven)
                }
            }
        }
    }
}

@Composable
private fun ServiceChip(name: String, on: Boolean) {
    val state = stringResource(if (on) R.string.ai_on else R.string.ai_off)
    Row(Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.7f)).padding(horizontal = 10.dp, vertical = 5.dp)
        .semantics(mergeDescendants = true) { contentDescription = "$name $state" },
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (on) Ok else Muted))
        Spacer(Modifier.width(6.dp))
        Text(name, style = MaterialTheme.typography.labelLarge, color = Ink, maxLines = 1, softWrap = false)
    }
}

/** The other AI features, one tap away: voice notes (Gemini + ElevenLabs), the parent's voice (ElevenLabs), scanning (Gemini). */
@Composable
private fun AiTools(ui: UiData, nav: Navigator) {
    val tools = buildList {
        add(Triple(R.string.voice_notes, Icons.Filled.RecordVoiceOver, Screen.VoiceNotes))
        if (ui.can("manage_medicines")) add(Triple(R.string.scan_prescription, Icons.Filled.DocumentScanner, Screen.Medicines))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        tools.forEach { (label, icon, screen) -> ToolTile(stringResource(label), icon, Modifier.weight(1f)) { nav.go(screen) } }
    }
}

@Composable
private fun ToolTile(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = MaterialTheme.shapes.large, modifier = modifier.heightIn(min = 92.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, tint = Orange, modifier = Modifier.size(28.dp))
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 2)
        }
    }
}

@Composable
private fun Bubble(m: AiMessage) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.mine) Arrangement.End else Arrangement.Start) {
        Card(colors = CardDefaults.cardColors(containerColor = if (m.mine) Orange else Paper),
            shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth(0.85f)) {
            Column(Modifier.padding(14.dp).semantics(mergeDescendants = true) { if (!m.mine) liveRegion = LiveRegionMode.Polite }) {
                Text(m.text, color = Ink, style = MaterialTheme.typography.bodyLarge)
                if (!m.mine && m.source != "error") Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(when (m.source) {
                        "gemini" -> R.string.ai_src_gemini
                        "reasoner" -> R.string.ai_src_reasoner
                        else -> R.string.ai_src_template
                    }), style = MaterialTheme.typography.labelMedium, color = Muted, modifier = Modifier.weight(1f))
                    IconButton(onClick = { NaturalVoice.say(m.text) }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.read_aloud))
                    }
                }
            }
        }
    }
}


// ------------------------------------------------------------------ ElevenLabs voice studio (big card)

/** The voice studio, front and centre: sung lullabies (ElevenLabs) and lullabies in a family member's own voice. */
@Composable
private fun VoiceStudioCard(onOpen: () -> Unit) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "wave")
    val phase by t.animateFloat(0f, (2 * Math.PI).toFloat(), androidx.compose.animation.core.infiniteRepeatable(
        androidx.compose.animation.core.tween(1600, easing = androidx.compose.animation.core.LinearEasing)), label = "p")
    Card(onClick = onOpen, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFFFFE6CC), Color(0xFFF7B267), Orange)))) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.GraphicEq, null, tint = Ink, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.vs_card_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = Ink)
                }
                Text(stringResource(R.string.vs_card_sub), style = MaterialTheme.typography.bodyLarge, color = Ink)
                // A soft moving waveform: the voice, singing.
                androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(56.dp)) {
                    val bars = 36
                    val w = size.width / bars
                    for (i in 0 until bars) {
                        val a = (0.25f + 0.75f * kotlin.math.abs(kotlin.math.sin(phase + i * 0.45f) * kotlin.math.sin(i * 0.21f + 0.5f)))
                        val h = size.height * a
                        drawRoundRect(Ink.copy(alpha = 0.75f), topLeft = androidx.compose.ui.geometry.Offset(i * w + w * 0.2f, (size.height - h) / 2),
                            size = androidx.compose.ui.geometry.Size(w * 0.6f, h), cornerRadius = androidx.compose.ui.geometry.CornerRadius(w, w))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(R.string.lul_twinkle, R.string.lul_hush, R.string.lul_rockabye).forEach {
                        Text(stringResource(it, ""), style = MaterialTheme.typography.labelLarge, color = Ink, maxLines = 1,
                            modifier = Modifier.weight(1f).clip(CircleShape).background(Color.White.copy(alpha = 0.6f)).padding(horizontal = 10.dp, vertical = 6.dp))
                    }
                }
                androidx.compose.material3.Button(onClick = onOpen, colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.vs_open), fontWeight = FontWeight.Bold) }
            }
        }
    }
}

// ------------------------------------------------------------------ Gemini: deep questions through the NOEMA connector

/** Drifting aurora glows and a breathing gradient sparkle (our own drawing, in the style of AI assistants). */
@Composable
private fun AuroraSpark(modifier: Modifier) {
    val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "aurora")
    fun anim(ms: Int, label: String) = androidx.compose.animation.core.infiniteRepeatable<Float>(
        androidx.compose.animation.core.tween(ms, easing = androidx.compose.animation.core.FastOutSlowInEasing),
        androidx.compose.animation.core.RepeatMode.Reverse)
    val a by t.animateFloat(0f, 1f, anim(5200, "a"), label = "a")
    val b by t.animateFloat(0f, 1f, anim(6800, "b"), label = "b")
    val pulse by t.animateFloat(0.86f, 1.08f, anim(1400, "p"), label = "p")
    val spin by t.animateFloat(-12f, 12f, anim(3000, "s"), label = "s")
    androidx.compose.foundation.Canvas(modifier) {
        val w = size.width; val h = size.height
        fun glow(c: Color, x: Float, y: Float, r: Float) = drawCircle(
            androidx.compose.ui.graphics.Brush.radialGradient(listOf(c.copy(alpha = 0.55f), Color.Transparent), center = androidx.compose.ui.geometry.Offset(x, y), radius = r),
            radius = r, center = androidx.compose.ui.geometry.Offset(x, y))
        glow(Color(0xFF3B5BFF), w * (0.25f + 0.2f * a), h * (0.35f + 0.25f * b), w * 0.55f)
        glow(Color(0xFF16A36A), w * (0.75f - 0.2f * b), h * (0.75f - 0.2f * a), w * 0.45f)
        glow(Color(0xFFE5484D), w * (0.7f - 0.15f * a), h * (0.2f + 0.15f * b), w * 0.35f)
        // The sparkle: a four-point star with a multicolour gradient and a soft halo.
        val cx = w / 2; val cy = h * 0.45f; val r = minOf(w, h) * 0.16f * pulse
        drawCircle(androidx.compose.ui.graphics.Brush.radialGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Transparent),
            center = androidx.compose.ui.geometry.Offset(cx, cy), radius = r * 2.2f), radius = r * 2.2f, center = androidx.compose.ui.geometry.Offset(cx, cy))
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(cx, cy - r)
            quadraticTo(cx, cy, cx + r * 0.78f, cy); quadraticTo(cx, cy, cx, cy + r)
            quadraticTo(cx, cy, cx - r * 0.78f, cy); quadraticTo(cx, cy, cx, cy - r); close()
        }
        rotate(spin, androidx.compose.ui.geometry.Offset(cx, cy)) {
            drawPath(path, androidx.compose.ui.graphics.Brush.sweepGradient(
                listOf(Color(0xFF4C8DFF), Color(0xFFB36BFF), Color(0xFFFF5C8A), Color(0xFFFFB347), Color(0xFF34C77B), Color(0xFF4C8DFF)),
                center = androidx.compose.ui.geometry.Offset(cx, cy)))
        }
    }
}

@Composable
private fun GeminiDeepCard(ui: UiData) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var q by remember { mutableStateOf("") }
    fun openGemini(question: String) {
        if (question.isBlank()) return
        val prompt = context.getString(R.string.gem_prompt, ui.babyName, question.trim())
        val cm = context.getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("NOEMA question", prompt))
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, prompt)
            .setPackage("com.google.android.apps.bard").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { context.startActivity(send) }.isSuccess
        if (!ok) runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://gemini.google.com/app")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        android.widget.Toast.makeText(context, R.string.gem_copied, android.widget.Toast.LENGTH_LONG).show()
    }
    Card(shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = Color(0xFF0B0D17)), modifier = Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth()) {
            AuroraSpark(Modifier.matchParentSize())
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Spacer(Modifier.height(96.dp))
                Text(stringResource(R.string.gem_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = Color.White)
                Text(stringResource(R.string.gem_sub, ui.babyName), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.8f))
                Row(Modifier.fillMaxWidth().clip(CircleShape).background(Color(0xFF1E2233)).padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.foundation.text.BasicTextField(q, { q = it }, singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(Color.White),
                        modifier = Modifier.weight(1f).padding(vertical = 14.dp),
                        decorationBox = { inner -> if (q.isEmpty()) Text(stringResource(R.string.gem_hint), color = Color.White.copy(alpha = 0.5f)); inner() })
                    IconButton(onClick = { openGemini(q) }, enabled = q.isNotBlank()) {
                        Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.send), tint = if (q.isNotBlank()) Color.White else Color.White.copy(alpha = 0.4f))
                    }
                }
                listOf(R.string.gem_q1, R.string.gem_q2, R.string.gem_q3).forEach { id ->
                    val text = stringResource(id, ui.babyName)
                    Text(text, style = MaterialTheme.typography.bodyMedium, color = Color.White,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.08f))
                            .clickable { openGemini(text) }.padding(horizontal = 14.dp, vertical = 10.dp))
                }
            }
        }
    }
}
