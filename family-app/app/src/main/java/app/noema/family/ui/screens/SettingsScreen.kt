package app.noema.family.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.ui.Muted
import app.noema.family.ui.Paper
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.SecondaryButton
import app.noema.family.ui.components.SectionTitle
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, onLargeText: (Boolean) -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val session = AppState.session
    var speak by remember { mutableStateOf(session.speakAlerts) }
    var large by remember { mutableStateOf(session.largeText) }
    var privacy by remember { mutableStateOf<JSONObject?>(null) }
    var prefs by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Unit) { prefs = runCatching { AppState.api!!.alertPrefs(ui.babyId) }.getOrNull() }
    fun savePrefs(change: JSONObject.() -> Unit) = scope.launch {
        val p = JSONObject((prefs ?: JSONObject()).toString()).apply(change)
        prefs = runCatching { AppState.api!!.putAlertPrefs(ui.babyId, p) }.getOrDefault(prefs)
    }
    var saveError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { if (ui.can("view_live")) privacy = runCatching { AppState.api!!.privacy(ui.babyId) }.getOrNull() }

    fun save(change: JSONObject.() -> Unit) = scope.launch {
        val s = JSONObject((ui.settings ?: JSONObject().put("snapshots", true).put("event_clips", false).put("rewind_hours", 4)).toString())
        s.change()
        saveError = runCatching { AppState.saveSettings(s) }.exceptionOrNull()?.message
    }

    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.settings), onBack) {
            NoemaMascot(
                type = BotAvatarType.HEXAGON,
                messages = listOf("Tune alerts, privacy, and soothe rules here.", "Quiet hours keep late nights calm."),
                size = 34.dp,
            )
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            // ---------------- accessibility
            SectionTitle(stringResource(R.string.accessibility))
            ToggleRow(stringResource(R.string.speak_alerts), stringResource(R.string.speak_alerts_desc), speak) {
                speak = it
                session.speakAlerts = it
                session.speakChosen = true
            }
            ToggleRow(stringResource(R.string.large_text), stringResource(R.string.large_text_desc), large) {
                large = it
                session.largeText = it
                onLargeText(it)
            }
            Text(stringResource(R.string.language), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                modifier = Modifier.padding(top = 8.dp))
            app.noema.family.ui.screens.LanguagePicker()
            var natural by remember { mutableStateOf(session.naturalVoice) }
            if (ui.voice?.optBoolean("natural_voice") == true)
                ToggleRow(stringResource(R.string.natural_voice), stringResource(R.string.natural_voice_desc), natural) {
                    natural = it
                    session.naturalVoice = it
                }

            // ---------------- my alerts (this person only)
            prefs?.let { p ->
                SectionTitle(stringResource(R.string.my_alerts))
                Text(stringResource(R.string.min_level), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("watch" to R.string.level_watch, "urgent" to R.string.level_urgent, "emergency" to R.string.level_emergency)
                        .forEach { (lvl, label) ->
                            FilterChip(p.optString("min_severity", "watch") == lvl, { savePrefs { put("min_severity", lvl) } },
                                { Text(stringResource(label)) }, Modifier.heightIn(min = 48.dp))
                        }
                }
                val quiet = !p.isNull("quiet_start") && p.optString("quiet_start").isNotBlank()
                ToggleRow(stringResource(R.string.quiet_hours), stringResource(R.string.quiet_hours_desc), quiet) { on ->
                    savePrefs {
                        if (on) { put("quiet_start", "22:00"); put("quiet_end", "06:30") }
                        else { put("quiet_start", JSONObject.NULL); put("quiet_end", JSONObject.NULL) }
                    }
                }
                val muted = p.optJSONArray("muted")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
                Text(stringResource(R.string.muted_title), style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("room" to R.string.cat_room, "device" to R.string.cat_device, "soothe" to R.string.cat_soothe,
                        "crying" to R.string.cat_crying).forEach { (cat, label) ->
                        FilterChip(cat in muted, {
                            val next = if (cat in muted) muted - cat else muted + cat
                            savePrefs { put("muted", org.json.JSONArray(next)) }
                        }, { Text(stringResource(label)) }, Modifier.heightIn(min = 48.dp))
                    }
                }
            }

            // ---------------- privacy & recording
            ui.settings?.let { s ->
                val canEdit = ui.can("manage_devices")
                SectionTitle(stringResource(R.string.privacy_settings))
                ToggleRow(stringResource(R.string.snapshots_title), stringResource(R.string.snapshots_desc),
                    s.optBoolean("snapshots", true), enabled = canEdit) { v -> save { put("snapshots", v) } }
                ToggleRow(stringResource(R.string.event_clips_title), stringResource(R.string.event_clips_desc),
                    s.optBoolean("event_clips", false), enabled = canEdit) { v -> save { put("event_clips", v) } }
                Text(stringResource(R.string.rewind_hours_title), style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 12.dp))
                Text(stringResource(R.string.rewind_hours_desc), color = Muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 1, 2, 3, 4).forEach { h ->
                        FilterChip(selected = s.optDouble("rewind_hours", 4.0).toInt() == h, enabled = canEdit,
                            onClick = { save { put("rewind_hours", h) } },
                            label = { Text(if (h == 0) stringResource(R.string.off) else stringResource(R.string.hours, h)) },
                            modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                SectionTitle(stringResource(R.string.family_settings))
                ToggleRow(stringResource(R.string.auto_soothe), stringResource(R.string.auto_soothe_desc),
                    s.optBoolean("auto_soothe", false), enabled = canEdit) { v -> save { put("auto_soothe", v) } }
                ToggleRow(stringResource(R.string.noisy_room), stringResource(R.string.noisy_room_desc),
                    s.optBoolean("noisy_room", false), enabled = canEdit) { v -> save { put("noisy_room", v) } }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("lullaby" to R.string.lullaby, "white_noise" to R.string.white_noise, "shush" to R.string.shush,
                        "parent_voice" to R.string.parent_voice).forEach { (snd, label) ->
                        FilterChip(s.optString("soothe_sound", "lullaby") == snd, { save { put("soothe_sound", snd) } },
                            { Text(stringResource(label)) }, Modifier.heightIn(min = 48.dp), enabled = canEdit)
                    }
                }
                Text(stringResource(R.string.escalation_title), style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 12.dp))
                Text(stringResource(R.string.escalation_desc), color = Muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30, 60, 120, 300).forEach { sec ->
                        FilterChip(s.optInt("escalation_seconds", 120) == sec, { save { put("escalation_seconds", sec) } },
                            { Text(if (sec < 60) stringResource(R.string.seconds_demo, sec) else stringResource(R.string.minutes, sec / 60)) },
                            Modifier.heightIn(min = 48.dp), enabled = canEdit)
                    }
                }
                Text(stringResource(R.string.alone_title), style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 12.dp))
                Text(stringResource(R.string.alone_desc), color = Muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0.5, 1.0, 2.0, 5.0, 10.0, 15.0).forEach { m ->
                        FilterChip(selected = s.optDouble("alone_minutes", 5.0) == m, enabled = canEdit,
                            onClick = { save { put("alone_minutes", m) } },
                            label = { Text(if (m < 1) stringResource(R.string.seconds_demo, (m * 60).toInt()) else stringResource(R.string.minutes, m.toInt())) },
                            modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }

            // ---------------- what left the room phones
            privacy?.let { p ->
                SectionTitle(stringResource(R.string.privacy_title))
                Card(colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val devices = p.optJSONArray("devices")
                        var frames = 0L
                        if (devices != null) for (i in 0 until devices.length()) frames += devices.getJSONObject(i).optLong("frames_analysed", 0)
                        Text(stringResource(R.string.privacy_frames, frames))
                        Text(stringResource(R.string.privacy_events, p.optInt("events_received")))
                        val up = p.optJSONObject("uploads") ?: JSONObject()
                        fun mb(kind: String) = (up.optJSONObject(kind)?.optLong("bytes", 0) ?: 0) / 1_048_576.0
                        Text(stringResource(R.string.privacy_uploads,
                            up.optJSONObject("snapshot")?.optInt("count") ?: 0, "%.1f".format(mb("snapshot")),
                            "%.1f".format(mb("event") + mb("rewind"))))
                        Text(stringResource(R.string.privacy_note), color = Muted)
                    }
                }
            }

            // ---------------- demo: recorded video instead of camera
            if (ui.can("manage_devices") && ui.devices.isNotEmpty()) {
                SectionTitle(stringResource(R.string.video_source))
                Text(stringResource(R.string.video_source_desc), color = Muted)
                ui.devices.forEach { d ->
                    val hb = d.optJSONObject("last_heartbeat")
                    val files = hb?.optJSONArray("video_files")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
                    Text("${d.optString("name")} · ${d.optString("room")}", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = hb?.optString("video_source") != "file", onClick = {
                            scope.launch { runCatching { AppState.sendCommand(JSONObject().put("action", "use_video_source").put("source", "camera"), d.optString("id")) } }
                        }, label = { Text(stringResource(R.string.use_camera)) }, modifier = Modifier.heightIn(min = 48.dp))
                        files.forEach { f ->
                            FilterChip(selected = false, onClick = {
                                scope.launch { runCatching { AppState.sendCommand(JSONObject().put("action", "use_video_source")
                                    .put("source", "file").put("file_name", f), d.optString("id")) } }
                            }, label = { Text(f) }, modifier = Modifier.heightIn(min = 48.dp))
                        }
                    }
                }
            }

            // ---------------- account
            SectionTitle(stringResource(R.string.account))
            Text(stringResource(R.string.signed_in_as, ui.me?.optString("name") ?: "", ui.role))
            SecondaryButton(stringResource(R.string.sign_out), { AppState.logout() },
                Modifier.fillMaxWidth().padding(vertical = 16.dp))
        }
    }
}

/** A whole-row switch: one tap target, read by TalkBack as a single switch with its description. */
@Composable
private fun ToggleRow(title: String, description: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(description, color = Muted, style = MaterialTheme.typography.bodyMedium)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
