package app.noema.family.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.push.AudioOut
import app.noema.family.push.NaturalVoice
import app.noema.family.push.VoiceRecorder
import app.noema.family.ui.Danger
import app.noema.family.ui.Ink
import app.noema.family.ui.Muted
import app.noema.family.ui.Ok
import app.noema.family.ui.Orange
import app.noema.family.ui.Paper
import app.noema.family.ui.botavatars.BotAvatarFace
import app.noema.family.ui.botavatars.BotAvatarState
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.BigButton
import app.noema.family.ui.components.SecondaryButton
import app.noema.family.ui.components.SectionTitle
import app.noema.family.ui.components.localTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate

// ------------------------------------------------------------------ daily story

/** "Aarav's day": today so far or yesterday, written by NOEMA-Reasoner, read aloud on request. */
@Composable
fun StoryCard() {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    var yesterday by remember { mutableStateOf(false) }
    var story by remember { mutableStateOf<JSONObject?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(yesterday, ui.babyId) {
        loading = true
        val day = if (yesterday) LocalDate.now().minusDays(1).toString() else null
        story = runCatching { AppState.api!!.story(ui.babyId, day, AppState.lang) }.getOrNull()
        loading = false
    }
    Card(colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.story_title, ui.babyName),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                NoemaMascot(
                    type = BotAvatarType.FLOWER,
                    messages = listOf("Today's chapter, distilled from the nursery.", "Tap Read aloud to listen hands-free."),
                    state = if (loading) BotAvatarState.WORKING else BotAvatarState.DEFAULT,
                    size = 34.dp,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!yesterday, { yesterday = false }, { Text(stringResource(R.string.today_so_far)) }, Modifier.heightIn(min = 48.dp))
                FilterChip(yesterday, { yesterday = true }, { Text(stringResource(R.string.yesterday)) }, Modifier.heightIn(min = 48.dp))
            }
            when {
                loading -> CircularProgressIndicator()
                story == null -> Text(stringResource(R.string.story_unavailable), color = Muted)
                else -> {
                    val text = story!!.optString("text")
                    Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SecondaryButton(stringResource(R.string.read_aloud), { NaturalVoice.say(text) }, icon = Icons.AutoMirrored.Filled.VolumeUp)
                        Spacer(Modifier.width(8.dp))
                        Text(sourceLabel(story!!.optString("source")), color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun sourceLabel(source: String) = when (source) {
    "reasoner" -> stringResource(R.string.written_by_reasoner)
    "gemini" -> stringResource(R.string.written_by_gemini)
    else -> stringResource(R.string.written_by_templates)
}

// ------------------------------------------------------------------ Ask NOEMA

/** Ask NOEMA in your own words (typed or spoken); answers come only from this baby's records. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AskScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val chat = remember { mutableStateListOf<Pair<Boolean, String>>() }  // (from me?, text)
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    fun ask(q: String) {
        if (q.isBlank() || busy) return
        chat += true to q
        input = ""
        busy = true
        scope.launch {
            val a = runCatching { AppState.api!!.ask(ui.babyId, q, AppState.lang).optString("answer") }.getOrElse { it.message ?: "?" }
            chat += false to a
            busy = false
            if (AppState.session.speakAlerts) NaturalVoice.say(a)
            list.animateScrollToItem(chat.size)
        }
    }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) {
            r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(::ask)
        }
    }
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.ask_noema), onBack) {
            NoemaMascot(
                type = BotAvatarType.CLOVER,
                messages = listOf(
                    if (busy) "Looking through ${ui.babyName}'s records…" else "Ask me anything about ${ui.babyName}'s day.",
                    "Every answer comes straight from logged care and room sensors.",
                ),
                state = if (busy) BotAvatarState.WORKING else BotAvatarState.DEFAULT,
                size = 34.dp,
                color = Orange,
                face = BotAvatarFace.MOUTH,
            )
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), state = list) {
            // Suggestions only until the first question; then the conversation has the screen.
            if (chat.isEmpty()) item {
                Text(stringResource(R.string.ask_hint, ui.babyName), color = Muted, modifier = Modifier.padding(vertical = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(R.string.q_last_feed, R.string.q_sleep, R.string.q_crying, R.string.q_medicine, R.string.q_next_nap, R.string.q_now)
                        .forEach { id -> val q = stringResource(id, ui.babyName); SecondaryButton(q, { ask(q) }) }
                }
            }
            items(chat) { (mine, text) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                    Card(colors = CardDefaults.cardColors(containerColor = if (mine) Orange else Paper),
                        shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(0.85f)) {
                        Column(Modifier.padding(14.dp).semantics(mergeDescendants = true) { if (!mine) liveRegion = LiveRegionMode.Polite }) {
                            Text(text, color = Ink, style = MaterialTheme.typography.bodyLarge)
                            if (!mine) IconButton(onClick = { NaturalVoice.say(text) }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.read_aloud))
                            }
                        }
                    }
                }
            }
            if (busy) item { CircularProgressIndicator(Modifier.padding(8.dp)) }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(input, { input = it }, placeholder = { Text(stringResource(R.string.ask_placeholder)) },
                modifier = Modifier.weight(1f), singleLine = true)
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

// ------------------------------------------------------------------ recording (shared)

/** One big record button: tap to start, tap to stop. Asks for the microphone the first time. */
@Composable
private fun RecordButton(label: String, onRecorded: (ByteArray) -> Unit) {
    val context = LocalContext.current
    val recorder = remember { VoiceRecorder(context) }
    var recording by remember { mutableStateOf(false) }
    var seconds by remember { mutableStateOf(0L) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) recording = recorder.start()
    }
    LaunchedEffect(recording) { while (recording) { seconds = recorder.seconds; delay(250) } }
    Button(
        onClick = {
            if (recording) {
                recording = false
                recorder.stop()?.let(onRecorded)
            } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                AudioOut.stop()
                recording = recorder.start()
            } else mic.launch(Manifest.permission.RECORD_AUDIO)
        },
        modifier = Modifier.fillMaxWidth().height(72.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (recording) Danger else Ink, contentColor = Color.White),
    ) {
        Icon(if (recording) Icons.Filled.Stop else Icons.Filled.Mic, null)
        Spacer(Modifier.width(8.dp))
        Text(if (recording) stringResource(R.string.stop_recording, seconds) else label, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

private suspend fun playAsset(assetId: String) {
    val bytes = runCatching { AppState.api!!.bytes("/v1/babies/${AppState.ui.value.babyId}/voice/assets/$assetId/file") }.getOrNull() ?: return
    val ext = if (bytes.size > 3 && bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte()) "mp3" else "m4a"
    AudioOut.play(bytes, ext)
}

// ------------------------------------------------------------------ voice notes

/** Talk to the nanny (or the parents) in your language; they hear it in theirs. */
@Composable
fun VoiceNotesScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var notes by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var to by remember { mutableStateOf(if (ui.role == "caregiver") "parents" else "caregivers") }
    var sending by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    suspend fun reload() { notes = runCatching { AppState.api!!.voiceNotes(ui.babyId, AppState.lang) }.getOrDefault(emptyList()) }
    LaunchedEffect(Unit) { while (true) { reload(); delay(20_000) } }
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.voice_notes), onBack) {
            NoemaMascot(
                type = BotAvatarType.CLOUD,
                messages = listOf(
                    if (sending) "Translating and sending your note…" else "Speak in your language—family hears it in theirs.",
                    "Tap Play original anytime for the raw recording.",
                ),
                state = if (sending) BotAvatarState.WORKING else BotAvatarState.DEFAULT,
                size = 34.dp,
            )
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.voice_notes_hint), color = Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("caregivers" to R.string.to_nanny, "parents" to R.string.to_parents, "family" to R.string.to_family).forEach { (k, l) ->
                    FilterChip(to == k, { to = k }, { Text(stringResource(l)) }, Modifier.heightIn(min = 48.dp))
                }
            }
            RecordButton(stringResource(R.string.record_note)) { audio ->
                sending = true
                message = null
                scope.launch {
                    message = runCatching { AppState.api!!.sendVoiceNote(ui.babyId, audio, to) }.fold({ "ok" }, { "!" + it.message })
                    sending = false
                    reload()
                }
            }
            if (sending) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.padding(end = 12.dp)); Text(stringResource(R.string.sending_note))
            }
            message?.let { Text(if (it == "ok") stringResource(R.string.note_sent) else it.drop(1), color = if (it == "ok") Ok else Danger,
                fontWeight = FontWeight.Bold, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            SectionTitle(stringResource(R.string.recent_notes))
            if (notes.isEmpty()) Text(stringResource(R.string.no_notes), color = Muted)
            notes.forEach { n -> VoiceNoteCard(n) }
        }
    }
}

@Composable
private fun VoiceNoteCard(n: JSONObject) {
    val scope = rememberCoroutineScope()
    val mine = n.optBoolean("mine")
    val text = n.optString("text").takeIf { it.isNotBlank() && it != "null" }
    val translated = n.optString("translated_audio_id").takeIf { it.isNotBlank() && it != "null" }
    Card(colors = CardDefaults.cardColors(containerColor = if (mine) Paper else Orange.copy(alpha = 0.18f)), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text((if (mine) stringResource(R.string.you) else n.optString("from")) + " · " + localTime(n.optString("created_at")),
                fontWeight = FontWeight.Bold)
            text?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            if (!mine && translated == null && text != null && n.optString("lang") != AppState.lang)
                Text(stringResource(R.string.not_translated), color = Muted, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (translated != null && !mine) BigButton(stringResource(R.string.play_in_my_language), { scope.launch { playAsset(translated) } },
                    icon = Icons.Filled.PlayArrow)
                SecondaryButton(stringResource(R.string.play_original), { scope.launch { playAsset(n.optString("audio_id")) } },
                    icon = Icons.Filled.PlayArrow)
                if (translated == null && text != null && !mine) SecondaryButton(stringResource(R.string.read_aloud), { NaturalVoice.say(text) },
                    icon = Icons.AutoMirrored.Filled.VolumeUp)
            }
        }
    }
}

// ------------------------------------------------------------------ the parent's voice for soothing

/** Record your voice once; the room phone can play it to settle the baby (and say new words in it). */
@Composable
fun ParentVoiceScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var assets by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val natural = ui.voice?.optBoolean("natural_voice") == true
    suspend fun reload() { assets = runCatching { AppState.api!!.voiceAssets(ui.babyId) }.getOrDefault(emptyList()) }
    LaunchedEffect(Unit) { reload() }
    fun play(id: String) = scope.launch {
        val ok = runCatching { AppState.sendCommand(JSONObject().put("action", "play_sound").put("sound", "parent_voice")
            .put("asset_id", id).put("volume", 0.7).put("duration_s", 300)) }.isSuccess
        message = if (ok) "sent" else "!"
    }
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.your_voice), onBack) {
            NoemaMascot(
                type = BotAvatarType.CAT,
                messages = listOf(
                    if (busy) "Preparing your soothing audio…" else "A familiar voice settles baby fastest.",
                    "Record once and play softly from the room phone.",
                ),
                state = if (busy) BotAvatarState.WORKING else BotAvatarState.DEFAULT,
                size = 34.dp,
            )
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.your_voice_hint), style = MaterialTheme.typography.bodyLarge)
            RecordButton(stringResource(R.string.record_soothing)) { audio ->
                busy = true
                scope.launch {
                    message = runCatching { AppState.api!!.addRecording(ui.babyId, audio, "Soothing") }
                        .fold({ if (it.optBoolean("voice_cloned")) "cloned" else "saved" }, { "!" + it.message })
                    busy = false
                    reload()
                }
            }
            if (natural && ui.role == "parent") SecondaryButton(stringResource(R.string.make_soothing_words), {
                busy = true
                scope.launch {
                    message = runCatching { AppState.api!!.makeSoothe(ui.babyId, AppState.lang) }.fold({ "saved" }, { "!" + it.message })
                    busy = false
                    reload()
                }
            }, Modifier.fillMaxWidth())
            if (!natural) Text(stringResource(R.string.natural_voice_off), color = Muted)
            if (busy) CircularProgressIndicator()
            message?.let { m ->
                Text(when (m) {
                    "cloned" -> stringResource(R.string.voice_saved_cloned)
                    "saved" -> stringResource(R.string.voice_saved)
                    "sent" -> stringResource(R.string.sent)
                    else -> m.drop(1).ifBlank { stringResource(R.string.could_not_send) }
                }, color = if (m.startsWith("!")) Danger else Ok, fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            SectionTitle(stringResource(R.string.saved_voices))
            if (assets.isEmpty()) Text(stringResource(R.string.no_voices), color = Muted)
            assets.forEach { a ->
                Card(colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text((if (a.optString("kind") == "soothe") stringResource(R.string.soothing_words) else stringResource(R.string.recording))
                            + " · " + a.optString("by") + " · " + localTime(a.optString("created_at")), fontWeight = FontWeight.Bold)
                        a.optString("text").takeIf { it.isNotBlank() && it != "null" }?.let { Text(it, color = Muted) }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (ui.can("send_commands")) BigButton(stringResource(R.string.play_in_room), { play(a.optString("id")) })
                            SecondaryButton(stringResource(R.string.listen), { scope.launch { playAsset(a.optString("id")) } }, icon = Icons.Filled.PlayArrow)
                            IconButton(onClick = { scope.launch { runCatching { AppState.api!!.deleteVoiceAsset(ui.babyId, a.optString("id")) }; reload() } },
                                modifier = Modifier.size(52.dp)) { Icon(Icons.Filled.Delete, stringResource(R.string.delete)) }
                        }
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------------ language

/** English / हिन्दी / தமிழ், inside the app (also changes what NOEMA writes and says to you). */
@Composable
fun LanguagePicker() {
    val context = LocalContext.current
    val current = AppState.lang
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
        listOf("en" to "English", "hi" to "हिन्दी", "ta" to "தமிழ்").forEach { (code, name) ->
            FilterChip(current == code, {
                if (current == code) return@FilterChip
                AppState.session.appLanguage = code
                if (Build.VERSION.SDK_INT >= 33) runCatching {
                    context.getSystemService(android.app.LocaleManager::class.java).applicationLocales = android.os.LocaleList.forLanguageTags(code)
                }
                AppState.languageChanged(code)
                (context as? Activity)?.recreate()
            }, { Text(name, fontSize = 17.sp) }, Modifier.heightIn(min = 52.dp))
        }
    }
}
