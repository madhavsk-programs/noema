package app.noema.family.ui.screens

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
        if (ui.can("send_commands")) add(Triple(R.string.your_voice, Icons.Filled.GraphicEq, Screen.ParentVoice))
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
