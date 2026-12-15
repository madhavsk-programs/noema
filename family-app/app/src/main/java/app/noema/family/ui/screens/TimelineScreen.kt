package app.noema.family.ui.screens

import androidx.compose.ui.text.font.FontWeight
import app.noema.family.ui.SleepIndigo
import app.noema.family.ui.botavatars.BotAvatarState
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BabyChangingStation
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.Dangerous
import androidx.compose.material.icons.filled.DirectionsWalk
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.LocalDrink
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PersonSearch
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SentimentDissatisfied
import androidx.compose.material.icons.filled.Sick
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.noema.family.R
import app.noema.family.data.UiData
import app.noema.family.ui.Danger
import app.noema.family.ui.Muted
import app.noema.family.ui.OrangeText
import app.noema.family.ui.Ok
import app.noema.family.ui.Warn
import app.noema.family.ui.components.Snapshot
import app.noema.family.ui.components.localTime
import app.noema.family.ui.severityColor
import org.json.JSONObject

/** The last 24 hours: room-phone events, care logs and alerts, newest first. */
@Composable
fun TimelineTab(ui: UiData) {
    LazyColumn(Modifier.fillMaxSize()) { timelineItems(ui) }
}

/** The timeline as list items, so a screen can put it under its own header in one scrolling list. */
fun androidx.compose.foundation.lazy.LazyListScope.timelineItems(ui: UiData) {
    val items = ui.timeline.filterNot {
        it.optString("type") == "detection" && it.optString("kind") == "cry" && it.optJSONObject("payload")?.optString("phase") == "start"
    }.distinctBy { it.optString("type") + it.optString("id") }
    if (items.isEmpty()) {
        item {
            Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NoemaMascot(BotAvatarType.CLOUD, listOf(stringResource(R.string.mq_timeline_empty)),
                    state = BotAvatarState.SLEEPING, size = 56.dp, color = SleepIndigo)
                Text(stringResource(R.string.timeline_empty), style = MaterialTheme.typography.titleMedium)
            }
        }
        return
    }
    item {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NoemaMascot(BotAvatarType.STAR, listOf(stringResource(R.string.mq_timeline_1), stringResource(R.string.mq_timeline_2)),
                size = 32.dp)
            Text(stringResource(R.string.h_everything), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
    }
    items(items, key = { it.optString("type") + it.optString("id") }) { item ->
        TimelineRow(item, ui)
        HorizontalDivider(Modifier.padding(start = 72.dp))
    }
}

private data class Line(val icon: ImageVector, val color: Color, val title: String, val detail: String? = null)

@Composable
private fun TimelineRow(item: JSONObject, ui: UiData) {
    val line = describe(item, ui)
    val p = item.optJSONObject("payload")
    val snapshot = p?.optString("snapshot_id")?.takeIf { it.isNotBlank() && it != "null" }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
            Icon(line.icon, contentDescription = null, tint = line.color, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(line.title, style = MaterialTheme.typography.bodyLarge)
            line.detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted) }
            if (snapshot != null) Snapshot(snapshot, stringResource(R.string.photo_of_event),
                Modifier.padding(top = 6.dp).fillMaxWidth().heightIn(max = 160.dp))
        }
        Spacer(Modifier.width(8.dp))
        Text(localTime(item.optString("ts")), color = Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun describe(item: JSONObject, ui: UiData): Line {
    val p = item.optJSONObject("payload") ?: JSONObject()
    val name = ui.babyName
    fun s(key: String) = p.optString(key).takeIf { it.isNotBlank() && it != "null" }
    return when (item.optString("type")) {
        "alert" -> Line(Icons.Filled.NotificationsActive, severityColor(s("severity")), s("title") ?: "", s("message"))
        "care_log" -> when (item.optString("kind")) {
            "feed" -> Line(Icons.Filled.LocalDrink, Ok,
                if (s("method") == "solids") stringResource(R.string.ate, s("food") ?: "")
                else stringResource(R.string.fed_ml, p.optDouble("amount_ml", 0.0).toInt()))
            "diaper" -> Line(Icons.Filled.BabyChangingStation, Warn,
                stringResource(R.string.diaper) + ": " + listOfNotNull(
                    if (p.optBoolean("wet")) stringResource(R.string.wet) else null,
                    if (p.optBoolean("dirty")) stringResource(R.string.dirty) else null).joinToString(" + "),
                s("stool_color"))
            "medicine" -> Line(Icons.Filled.Medication, OrangeText, "${s("medicine_name")} · ${s("status")}", s("note"))
            "activity" -> Line(Icons.Filled.DirectionsWalk, Ok, (s("activity") ?: "").replace('_', ' '),
                p.optDouble("duration_min").takeIf { !it.isNaN() }?.let { stringResource(R.string.minutes, it.toInt()) })
            "growth" -> Line(Icons.Filled.Straighten, OrangeText, stringResource(R.string.growth_check),
                "${p.optDouble("weight_kg")} kg · ${p.optDouble("height_cm")} cm")
            "temperature" -> Line(Icons.Filled.Thermostat, Danger, "${p.optDouble("celsius")} °C")
            else -> Line(Icons.Filled.EditNote, Muted, item.optString("kind"), s("note"))
        }
        else -> when (item.optString("kind")) {
            "cry" -> {
                val d = p.optDouble("duration_s", 0.0).toInt()
                Line(Icons.Filled.SentimentDissatisfied, OrangeText, stringResource(R.string.cried_for, d / 60, d % 60),
                    p.optJSONObject("reason_hint")?.optString("label")?.let { stringResource(R.string.maybe, it) })
            }
            "body" -> when (s("what")) {
                "sleep_start" -> Line(Icons.Filled.Bedtime, Muted, stringResource(R.string.fell_asleep))
                "wake" -> Line(Icons.Filled.WbSunny, Warn, stringResource(R.string.woke_up))
                "smile" -> Line(Icons.Filled.WbSunny, Ok, stringResource(R.string.smiled))
                "pain_signs" -> Line(Icons.Filled.WarningAmber, Danger,
                    stringResource(R.string.pain_signs_line, p.optDouble("pain_score", 0.0).toInt()))
                "face_covered" -> Line(Icons.Filled.WarningAmber, Danger, stringResource(R.string.face_covered))
                "face_visible" -> Line(Icons.Filled.WbSunny, Ok, stringResource(R.string.face_visible))
                "breathing_irregular" -> Line(Icons.Filled.WarningAmber, Danger, stringResource(R.string.breathing_irregular))
                else -> Line(Icons.Filled.WarningAmber, Danger, (s("what") ?: "").replace('_', ' '))
            }
            "cough" -> Line(Icons.Filled.Sick, Warn, stringResource(R.string.coughed))
            "zone" -> Line(Icons.Filled.WarningAmber, Danger,
                stringResource(if (s("transition") == "enter") R.string.entered_zone else R.string.left_zone, name, s("zone_name") ?: ""))
            "presence" -> Line(Icons.Filled.PersonSearch, if (s("what") in setOf("back_in_view", "in_cot", "adult_returned")) Ok else Danger,
                when (s("what")) {
                    "out_of_view" -> stringResource(R.string.p_out_of_view, name)
                    "back_in_view" -> stringResource(R.string.p_back_in_view, name)
                    "out_of_cot" -> stringResource(R.string.p_out_of_cot, name)
                    "in_cot" -> stringResource(R.string.p_in_cot, name)
                    "baby_alone" -> stringResource(R.string.p_alone, name)
                    "adult_returned" -> stringResource(R.string.p_adult_returned)
                    else -> (s("what") ?: "").replace('_', ' ')
                })
            "unknown_adult" -> Line(Icons.Filled.PersonSearch, Danger, stringResource(R.string.unknown_adult))
            "hazard_object" -> Line(Icons.Filled.Dangerous, Danger, stringResource(R.string.near, s("label") ?: "", name))
            "dangerous_sound" -> Line(Icons.Filled.Campaign, Danger, (s("label") ?: "").replace('_', ' '))
            "room_condition" -> Line(Icons.Filled.Thermostat, Warn, (s("what") ?: "").replace('_', ' '),
                "${p.optDouble("value").toInt()} ${s("unit") ?: ""}")
            "device_health" -> Line(Icons.Filled.PhoneAndroid, Muted, stringResource(R.string.room_phone_status, (s("what") ?: "").replace('_', ' ')))
            else -> Line(Icons.Filled.Circle, Muted, item.optString("kind"))
        }
    }
}
