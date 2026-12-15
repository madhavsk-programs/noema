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
                    messages = listOf(stringResource(R.string.mq_reasoner_1), stringResource(R.string.mq_reasoner_2)),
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

// ------------------------------------------------------------------ recording (shared)

/** One big record button: tap to start, tap to stop. Asks for the microphone the first time. */
@Composable
private fun RecordButton(label: String, maxSeconds: Long = 0, enabled: Boolean = true, onRecorded: (ByteArray) -> Unit) {
    val context = LocalContext.current
    val recorder = remember { VoiceRecorder(context) }
    var recording by remember { mutableStateOf(false) }
    var seconds by remember { mutableStateOf(0L) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) recording = recorder.start()
    }
    LaunchedEffect(recording) {
        while (recording) {
            seconds = recorder.seconds
            if (maxSeconds > 0 && seconds >= maxSeconds) { recording = false; recorder.stop()?.let(onRecorded); break }
            delay(250)
        }
    }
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
        enabled = enabled || recording,
        modifier = Modifier.fillMaxWidth().height(72.dp),
        colors = ButtonDefaults.buttonColors(containerColor = if (recording) Danger else Ink, contentColor = Color.White),
    ) {
        Icon(if (recording) Icons.Filled.Stop else Icons.Filled.Mic, null)
        Spacer(Modifier.width(8.dp))
        Text(if (recording) stringResource(R.string.stop_recording, seconds) else label, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
    if (recording && maxSeconds > 0) androidx.compose.material3.LinearProgressIndicator(
        progress = { (seconds.toFloat() / maxSeconds).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().height(8.dp))
}

private suspend fun playAsset(assetId: String) {
    val bytes = runCatching { AppState.api!!.bytes("/v1/babies/${AppState.ui.value.babyId}/voice/assets/$assetId/file") }.getOrNull() ?: return
    val ext = when {
        bytes.size > 3 && bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() -> "mp3"
        bytes.size > 3 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "wav"  // sung lullabies
        else -> "m4a"
    }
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
                    if (sending) stringResource(R.string.mq_reasoner_6) else stringResource(R.string.mq_reasoner_7),
                    stringResource(R.string.mq_reasoner_8),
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var assets by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val natural = ui.voice?.optBoolean("natural_voice") == true
    var family by remember { mutableStateOf<JSONObject?>(null) }  // whose copied voice exists, if any
    suspend fun reload() {
        assets = runCatching { AppState.api!!.voiceAssets(ui.babyId) }.getOrDefault(emptyList())
        family = runCatching { AppState.api!!.familyVoice(ui.babyId).optJSONObject("voice") }.getOrNull()
    }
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
                    if (busy) stringResource(R.string.mq_reasoner_9) else stringResource(R.string.mq_reasoner_10),
                    stringResource(R.string.mq_reasoner_11),
                ),
                state = if (busy) BotAvatarState.WORKING else BotAvatarState.DEFAULT,
                size = 34.dp,
            )
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Voice studio: read the script for 30 seconds; with consent, the voice is copied (ElevenLabs if the plan
            // allows, else the open-source Kyutai Pocket TTS) so NOEMA can read lullabies in it.
            val engines = buildList {
                if (ui.voice?.optBoolean("elevenlabs") == true) add("ElevenLabs" + (ui.voice?.optString("elevenlabs_tier")?.takeIf { it.isNotBlank() && it != "null" }?.let { " ($it)" } ?: ""))
                if (ui.voice?.optBoolean("pocket_tts") == true) add("Kyutai Pocket TTS (open source)")
            }
            if (engines.isNotEmpty()) Text(stringResource(R.string.vs_engines, engines.joinToString(" · ")), color = Muted,
                style = MaterialTheme.typography.labelLarge)
            // Stop everything, here and in the nursery.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { AudioOut.stop(); NaturalVoice.stop() }, modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Danger, contentColor = Color.White)) {
                    Icon(Icons.Filled.Stop, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.vs_stop_here), fontWeight = FontWeight.Bold)
                }
                if (ui.can("send_commands")) androidx.compose.material3.OutlinedButton(onClick = {
                    scope.launch { message = runCatching { AppState.sendCommand(JSONObject().put("action", "stop_sound")) }.fold({ "stopped" }, { "!" + it.message }) }
                }, modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
                    Icon(Icons.Filled.Stop, null, tint = Danger); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.vs_stop_room), fontWeight = FontWeight.Bold)
                }
            }
            Text(stringResource(R.string.vs_step1), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.vs_script), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(16.dp))
            }
            var speaker by remember { mutableStateOf(ui.me?.optString("name")?.substringBefore(" (").orEmpty()) }
            var consent by remember { mutableStateOf(false) }
            androidx.compose.material3.OutlinedTextField(speaker, { speaker = it }, label = { Text(stringResource(R.string.vs_whose)) },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Checkbox(consent, { consent = it })
                Text(stringResource(R.string.vs_consent), style = MaterialTheme.typography.bodyMedium)
            }
            RecordButton(stringResource(R.string.vs_record30), maxSeconds = 30, enabled = consent && speaker.isNotBlank()) { audio ->
                busy = true
                scope.launch {
                    message = runCatching { AppState.api!!.addRecording(ui.babyId, audio, speaker.ifBlank { "Soothing" }, speaker, consent) }
                        .fold({ when {
                            it.optBoolean("voice_cloned") -> "cloned"
                            it.optString("why_not") == "cloning_off" -> "!" + context.getString(R.string.vs_cloning_off)
                            else -> "saved"
                        } }, { "!" + it.message })
                    busy = false
                    reload()
                }
            }
            Text(stringResource(R.string.vs_step2), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            val owner = family?.optString("speaker")?.takeIf { it.isNotBlank() && it != "null" }
            fun make(song: String, voice: String) {
                busy = true
                scope.launch {
                    val made = runCatching { AppState.api!!.makeLullaby(ui.babyId, song, voice) }
                    message = made.fold({ "saved" }, { "!" + it.message })
                    made.getOrNull()?.optString("id")?.let { playAsset(it) }  // play it here straight away
                    busy = false; reload()
                }
            }
            listOf("twinkle" to R.string.lul_twinkle, "hush" to R.string.lul_hush, "rockabye" to R.string.lul_rockabye, "goodnight" to R.string.lul_goodnight)
                .forEach { (song, label) ->
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(label, ui.babyName), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (owner != null) BigButton(stringResource(R.string.vs_in_voice, owner), { make(song, "family") }, Modifier.weight(1f))
                            if (natural) SecondaryButton(stringResource(R.string.vs_noema_voice), { make(song, "noema") }, Modifier.weight(1f))
                        }
                    }
                }
            if (!natural) Text(stringResource(R.string.natural_voice_off), color = Muted)
            if (busy) CircularProgressIndicator()
            message?.let { m ->
                Text(when (m) {
                    "cloned" -> stringResource(R.string.voice_saved_cloned)
                    "saved" -> stringResource(R.string.voice_saved)
                    "sent" -> stringResource(R.string.sent)
                    "stopped" -> stringResource(R.string.vs_stopped)
                    else -> m.drop(1).ifBlank { stringResource(R.string.could_not_send) }
                }, color = if (m.startsWith("!")) Danger else Ok, fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            SectionTitle(stringResource(R.string.saved_voices))
            if (assets.isEmpty()) Text(stringResource(R.string.no_voices), color = Muted)
            assets.forEach { a ->
                Card(colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val text = a.optString("text").takeIf { it.isNotBlank() && it != "null" }
                        val title = a.optString("title").takeIf { it.isNotBlank() && it != "null" }
                        val lullaby = a.optString("kind") == "soothe" && title != null && text != null && !text.startsWith(title.take(20))
                        Text((when {
                            lullaby -> title!!
                            a.optString("kind") == "soothe" -> stringResource(R.string.soothing_words)
                            else -> stringResource(R.string.recording)
                        }) + " · " + a.optString("by").substringBefore(" (") + " · " + localTime(a.optString("created_at")), fontWeight = FontWeight.Bold)
                        if (!lullaby) text?.let { Text(it, color = Muted) }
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
