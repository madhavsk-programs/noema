package app.noema.family.ui.screens

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.data.Envelopes
import app.noema.family.ui.Cream
import app.noema.family.ui.Muted
import app.noema.family.ui.botavatars.BotAvatarState
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.SecondaryButton
import app.noema.family.ui.components.SectionTitle
import app.noema.family.ui.components.localTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

/**
 * Rewind: watch what happened in the room in the last few hours. The recording stays on the
 * room phone; only the minute you pick is sent, and it is deleted from the server after a day.
 */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RewindScreen(deviceId: String, title: String, onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    // The recording length comes from the room phone's latest heartbeat: fetch it fresh when Rewind opens.
    LaunchedEffect(deviceId) { AppState.refresh() }
    val device = ui.devices.firstOrNull { it.optString("id") == deviceId }
    val hb = device?.optJSONObject("last_heartbeat")
    val now = remember { Instant.now() }
    val from = hb?.optString("rewind_from")?.let { runCatching { Instant.parse(it) }.getOrNull() }
        ?: now.minusSeconds(((hb?.optDouble("rewind_minutes", 0.0) ?: 0.0) * 60).toLong())
    val availableMin = ((now.epochSecond - from.epochSecond) / 60f).coerceAtLeast(0f)
    var minutesAgo by remember { mutableFloatStateOf(minOf(5f, availableMin)) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf<Pair<JSONObject, Long>?>(null) } // clip, seek ms
    val ctx = LocalContext.current

    fun target(): Instant = now.minusSeconds((minutesAgo * 60).toLong())

    fun load(at: Instant) {
        loading = true
        message = null
        scope.launch {
            val requestId = Envelopes.newId("rw")
            val cmd = JSONObject().put("action", "rewind_request").put("request_id", requestId)
                .put("start", at.minusSeconds(20).toString()).put("end", at.plusSeconds(40).toString())
            val sent = runCatching { AppState.sendCommand(cmd, deviceId) }.isSuccess
            if (!sent) {
                loading = false
                message = ctx.getString(R.string.could_not_send)
                return@launch
            }
            // Wait for the room phone's upload: announced live, with a REST check as a fallback.
            // A request can return two minutes; pick the one that contains the chosen moment.
            val api = AppState.api!!
            suspend fun best(): JSONObject? = runCatching { api.clips(ui.babyId, requestId = requestId) }.getOrNull()
                ?.let { list -> list.firstOrNull { covers(it, at) } ?: list.firstOrNull() }
            val result = CompletableDeferred<JSONObject>()
            val jobs = listOf(
                launch {
                    val first = AppState.clips.first { it.optString("request_id") == requestId }
                    delay(2_500)
                    result.complete(best() ?: first)
                },
                launch {
                    delay(12_000)
                    while (!result.isCompleted) {
                        best()?.let { result.complete(it) }
                        delay(4_000)
                    }
                },
            )
            val clip = withTimeoutOrNull(45_000) { result.await() }
            jobs.forEach { it.cancel() }
            loading = false
            if (clip == null) message = ctx.getString(R.string.rewind_nothing)
            else {
                val start = Instant.parse(clip.optString("start"))
                playing = clip to ((at.toEpochMilli() - start.toEpochMilli()).coerceAtLeast(0))
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.rewind_title, title), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
            actions = {
                Box(Modifier.padding(end = 10.dp)) {
                    NoemaMascot(
                        type = BotAvatarType.MECH,
                        messages = listOf(
                            if (loading) "Fetching that minute from the room phone…" else "Scrub back to any recent moment.",
                            "Clips stay local on the room phone until picked.",
                        ),
                        state = if (loading) BotAvatarState.WORKING else BotAvatarState.DEFAULT,
                        size = 34.dp,
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = Cream),
        )
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            item {
                Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).background(Color.Black), contentAlignment = Alignment.Center) {
                    val p = playing
                    when {
                        p != null -> ClipPlayer(p.first, p.second)
                        loading -> CircularProgressIndicator(color = Color.White,
                            modifier = Modifier.semantics { contentDescription = ctx.getString(R.string.rewind_loading) })
                        else -> Text(stringResource(R.string.rewind_pick), color = Color.White, modifier = Modifier.padding(24.dp))
                    }
                }
                message?.let { Text(it, Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
            }
            if (availableMin < 1f) {
                item { Text(stringResource(R.string.rewind_none_yet), Modifier.padding(vertical = 16.dp), color = Muted) }
            } else {
                item {
                    val timeText = target().atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
                    SectionTitle(stringResource(R.string.rewind_at, timeText))
                    Text(stringResource(R.string.rewind_available, (availableMin / 60f).let { (it * 10).roundToInt() / 10f }), color = Muted)
                    Slider(
                        value = availableMin - minutesAgo,
                        onValueChange = { minutesAgo = availableMin - it },
                        valueRange = 0f..availableMin,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .semantics { stateDescription = timeText },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(stringResource(R.string.prev_minute), {
                            minutesAgo = (minutesAgo + 1).coerceAtMost(availableMin); load(target())
                        }, Modifier.weight(1f), icon = Icons.Filled.FastRewind)
                        SecondaryButton(stringResource(R.string.next_minute), {
                            minutesAgo = (minutesAgo - 1).coerceAtLeast(0f); load(target())
                        }, Modifier.weight(1f), icon = Icons.Filled.FastForward)
                    }
                    app.noema.family.ui.components.BigButton(stringResource(R.string.watch_this_moment), { load(target()) },
                        Modifier.fillMaxWidth().padding(vertical = 8.dp), enabled = !loading)
                }
                val events = ui.timeline.filter {
                    it.optString("type") != "care_log" &&
                        (it.optString("device_id").isBlank() || it.optString("device_id") == deviceId) &&
                        runCatching { Instant.parse(it.optString("ts")) }.getOrNull()?.isAfter(from) == true
                }.distinctBy { it.optString("type") + it.optString("id") }.take(40)
                if (events.isNotEmpty()) item { SectionTitle(stringResource(R.string.jump_to_event)) }
                items(events, key = { it.optString("type") + it.optString("id") }) { e ->
                    val at = Instant.parse(e.optString("ts"))
                    val p = e.optJSONObject("payload")
                    val label = p?.optString("title")?.takeIf { it.isNotBlank() }
                        ?: eventLabel(e.optString("kind"), p?.optString("what") ?: p?.optString("phase"))
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable {
                            minutesAgo = ((now.epochSecond - at.epochSecond) / 60f).coerceIn(0f, availableMin)
                            load(at)
                        }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(localTime(e.optString("ts")), fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 12.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

private fun covers(clip: JSONObject, at: Instant): Boolean {
    val start = runCatching { Instant.parse(clip.optString("start")) }.getOrNull() ?: return false
    return !at.isBefore(start) && at.isBefore(start.plusMillis((clip.optDouble("duration_s", 60.0) * 1000).toLong()))
}

/** Plays a protected clip from the backend (uses the signed-in user's token). */
@OptIn(UnstableApi::class)
@Composable
fun ClipPlayer(clip: JSONObject, seekMs: Long) {
    val context = LocalContext.current
    val api = AppState.api ?: return
    val url = api.url("/v1/babies/${AppState.ui.value.babyId}/clips/${clip.optString("clip_id")}/file")
    val player = remember(url) {
        ExoPlayer.Builder(context).build().apply {
            val source = ProgressiveMediaSource.Factory(DefaultHttpDataSource.Factory().setDefaultRequestProperties(api.authHeaders))
                .createMediaSource(MediaItem.fromUri(url))
            setMediaSource(source)
            prepare()
            seekTo(seekMs)
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView({ PlayerView(it).apply { this.player = player; setShowSubtitleButton(false) } },
        Modifier.fillMaxSize().semantics { contentDescription = context.getString(R.string.recorded_video) })
}

/** A plain name for a room-phone event (no internal codes). */
private fun eventLabel(kind: String, what: String?): String {
    val w = what?.takeIf { it.isNotBlank() && it != "null" }
    return when (kind) {
        "presence" -> when (w) { "out_of_view" -> "Out of view"; "back_in_view" -> "Back in view"; "baby_alone" -> "Alone in the room"
            "out_of_cot" -> "Out of the cot"; "adult_entered" -> "Someone came in"; "adult_left" -> "Room empty"
            else -> (w ?: "Movement").replace('_', ' ').replaceFirstChar { it.uppercase() } }
        "cry" -> "Crying"
        "hazard_object" -> "Dangerous object"
        "zone" -> "Danger zone"
        "dangerous_sound" -> "Loud sound"
        else -> listOfNotNull(kind, w).joinToString(" ").replace('_', ' ').replaceFirstChar { it.uppercase() }
    }
}
