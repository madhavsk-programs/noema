package app.noema.family.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.ui.Paper
import app.noema.family.ui.Ink
import app.noema.family.ui.Muted
import app.noema.family.ui.Orange
import app.noema.family.ui.severityColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.ConcurrentHashMap

/** Section heading, announced as a heading by TalkBack. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
        modifier = modifier.padding(top = 16.dp, bottom = 8.dp).semantics { heading() })
}

/** Primary action: at least 56 dp tall, high contrast (ink on orange). */
@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true) {
    Button(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 56.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Ink)) {
        if (icon != null) {
            Icon(icon, contentDescription = null)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 52.dp)) {
        if (icon != null) {
            Icon(icon, contentDescription = null)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, fontSize = 16.sp)
    }
}

@Composable
fun Dot(color: androidx.compose.ui.graphics.Color, size: Int = 12) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(color))
}

fun localTime(iso: String?): String {
    if (iso.isNullOrBlank()) return ""
    val t = runCatching { Instant.parse(iso) }.getOrNull()
        ?: runCatching { java.time.OffsetDateTime.parse(iso).toInstant() }.getOrNull() ?: return ""
    val z = t.atZone(ZoneId.systemDefault())
    val time = z.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
    return if (z.toLocalDate() == LocalDate.now()) time else z.format(DateTimeFormatter.ofPattern("d MMM")) + ", " + time
}

// ------------------------------------------------------------------ snapshots

private val imageCache = ConcurrentHashMap<String, ImageBitmap>()

/** A protected snapshot from the backend (loaded with the user's login). */
@Composable
fun Snapshot(clipId: String, description: String, modifier: Modifier = Modifier) {
    var img by remember(clipId) { mutableStateOf(imageCache[clipId]) }
    LaunchedEffect(clipId) {
        if (img != null) return@LaunchedEffect
        val api = AppState.api ?: return@LaunchedEffect
        val bytes = runCatching { api.bytes("/v1/babies/${AppState.ui.value.babyId}/clips/$clipId/file") }.getOrNull() ?: return@LaunchedEffect
        val bmp = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
        if (bmp != null) {
            imageCache[clipId] = bmp
            img = bmp
        }
    }
    img?.let { Image(it, contentDescription = description, contentScale = ContentScale.Crop,
        modifier = modifier.clip(RoundedCornerShape(12.dp))) }
}

// ------------------------------------------------------------------ alerts

/** One alert with what was observed vs usual, confidence, an optional photo and the acknowledge button. */
@Composable
fun AlertCard(alert: JSONObject, compact: Boolean = false, onWatchClip: ((String) -> Unit)? = null) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val status = alert.optString("status", "open")
    val open = status == "open" || status == "escalated"
    val color = severityColor(alert.optString("severity"))
    val conf = alert.optJSONObject("confidence")
    val reasons = alert.optJSONArray("reasons")
    Card(
        colors = CardDefaults.cardColors(containerColor = Paper),
        border = if (open) androidx.compose.foundation.BorderStroke(2.dp, color) else null,
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dot(color)
                Spacer(Modifier.width(8.dp))
                Text(alert.optString("title"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f))
                Text(localTime(alert.optString("ts")), color = Muted)
            }
            Text(alert.optString("message"), style = MaterialTheme.typography.bodyLarge)
            if (!compact && reasons != null) {
                val message = alert.optString("message")
                for (i in 0 until reasons.length()) {
                    val r = reasons.getJSONObject(i)
                    // Skip a reason that only repeats the message above.
                    if (r.optString("observed").isNotBlank() && message.contains(r.optString("observed").trim().trimEnd('.'))) continue
                    val usual = r.optString("usual").takeIf { it.isNotBlank() && it != "null" }
                    Text("• ${r.optString("signal")}: ${r.optString("observed")}" +
                        (usual?.let { "  (" + stringResource(R.string.usual, it) + ")" } ?: ""),
                        style = MaterialTheme.typography.bodyMedium, color = Muted)
                }
            }
            alert.optString("snapshot_id").takeIf { it.isNotBlank() && it != "null" && !compact }?.let {
                Snapshot(it, stringResource(R.string.photo_of_event), Modifier.fillMaxWidth().heightIn(max = 220.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.confidence, confidenceLabel(conf?.optString("level"))), color = Muted,
                    modifier = Modifier.weight(1f))
                alert.optString("clip_id").takeIf { it.isNotBlank() && it != "null" && onWatchClip != null }?.let { clip ->
                    SecondaryButton(stringResource(R.string.watch_clip), { onWatchClip!!(clip) })
                }
            }
            if (!compact && ui.can("ack_alerts") && alert.optString("severity") != "info") {
                var given by remember(alert.optString("alert_id")) { mutableStateOf<Boolean?>(null) }
                Text(stringResource(R.string.was_this_useful), color = Muted)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.FilterChip(given == true, {
                        given = true; AppState.feedback(alert.optString("alert_id"), true)
                    }, { Text("👍 " + stringResource(R.string.useful)) }, Modifier.heightIn(min = 48.dp))
                    androidx.compose.material3.FilterChip(given == false, {
                        given = false; AppState.feedback(alert.optString("alert_id"), false)
                    }, { Text("👎 " + stringResource(R.string.not_useful)) }, Modifier.heightIn(min = 48.dp))
                }
            }
            if (alert.optInt("escalation_level", 0) > 0 && open) {
                Text(stringResource(R.string.escalated_step, alert.optInt("escalation_level")), color = app.noema.family.ui.Danger,
                    fontWeight = FontWeight.SemiBold)
            }
            if (open && ui.can("ack_alerts")) {
                BigButton(stringResource(R.string.im_with_baby), { AppState.acknowledge(alert.optString("alert_id")) },
                    Modifier.fillMaxWidth())
            } else if (status == "acknowledged") {
                Text(stringResource(R.string.someone_is_with_baby), color = Muted)
            }
        }
    }
}

@Composable
fun confidenceLabel(level: String?): String = when (level) {
    "high" -> stringResource(R.string.conf_high)
    "medium" -> stringResource(R.string.conf_medium)
    "low" -> stringResource(R.string.conf_low)
    else -> "?"
}
