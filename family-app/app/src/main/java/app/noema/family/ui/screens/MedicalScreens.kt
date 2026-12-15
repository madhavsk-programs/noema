package app.noema.family.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.MonitorWeight
import androidx.compose.material.icons.filled.Vaccines
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.ui.CalmGreen
import app.noema.family.ui.Danger
import app.noema.family.ui.Ink
import app.noema.family.ui.Muted
import app.noema.family.ui.Navigator
import app.noema.family.ui.Ok
import app.noema.family.ui.Orange
import app.noema.family.ui.OrangeText
import app.noema.family.ui.Paper
import app.noema.family.ui.Peach
import app.noema.family.ui.Screen
import app.noema.family.ui.SleepIndigo
import app.noema.family.ui.Warn
import app.noema.family.ui.botavatars.BotAvatarFace
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.SectionTitle
import app.noema.family.ui.components.localTime
import org.json.JSONArray
import org.json.JSONObject

private fun JSONArray?.objects(): List<JSONObject> = this?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } } ?: emptyList()
private fun JSONObject.num(key: String): Double? = if (isNull(key) || !has(key)) null else optDouble(key).takeIf { !it.isNaN() }
private fun fmt(x: Double?): String = when {
    x == null -> "–"
    x % 1.0 == 0.0 -> x.toInt().toString()
    else -> "%.1f".format(x)
}

@Composable
private fun PeriodChips(options: List<Int>, selected: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { d -> FilterChip(selected = d == selected, onClick = { onSelect(d) }, label = { Text(stringResource(R.string.cp_days, d)) }) }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier, color: Color = Ink) {
    Card(colors = CardDefaults.cardColors(containerColor = Paper), shape = MaterialTheme.shapes.large, modifier = modifier) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold, color = color, maxLines = 1)
            Text(label, style = MaterialTheme.typography.labelLarge, color = Muted, maxLines = 2)
        }
    }
}

@Composable
private fun Findings(lines: List<String>, mascot: BotAvatarType, color: Color) {
    if (lines.isEmpty()) return
    Card(colors = CardDefaults.cardColors(containerColor = Peach), shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            NoemaMascot(mascot, lines.take(2), size = 44.dp, color = color, face = BotAvatarFace.MOUTH)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.cp_findings), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Ink)
                lines.forEach { Text("• $it", style = MaterialTheme.typography.bodyLarge, color = Ink) }
            }
        }
    }
}

/** Simple bar chart: one bar per value; `highlight` bars in the accent colour, the rest in a soft tone. */
@Composable
private fun Bars(values: List<Double?>, highlight: (Int) -> Boolean, labels: List<Pair<Int, String>>, description: String,
                 accent: Color = Orange, height: Int = 140) {
    val max = (values.filterNotNull().maxOrNull() ?: 0.0).coerceAtLeast(0.1)
    Column(Modifier.fillMaxWidth().semantics { contentDescription = description }) {
        Canvas(Modifier.fillMaxWidth().height(height.dp)) {
            val n = values.size.coerceAtLeast(1)
            val slot = size.width / n
            val w = slot * 0.7f
            values.forEachIndexed { i, v ->
                val h = ((v ?: 0.0) / max).toFloat() * size.height
                val color = if (v == null) Color(0x22000000) else if (highlight(i)) accent else accent.copy(alpha = 0.32f)
                drawRoundRect(color, topLeft = Offset(i * slot + (slot - w) / 2, size.height - h.coerceAtLeast(3f)),
                    size = Size(w, h.coerceAtLeast(3f)), cornerRadius = CornerRadius(w / 3, w / 3))
            }
        }
        Box(Modifier.fillMaxWidth().height(18.dp)) {
            labels.forEach { (i, text) ->
                Text(text, style = MaterialTheme.typography.labelSmall, color = Muted,
                    modifier = Modifier.fillMaxWidth(((i + 0.5f) / values.size.coerceAtLeast(1)).coerceIn(0.08f, 1f)).align(Alignment.CenterStart)
                        .padding(start = 0.dp), maxLines = 1)
            }
        }
    }
}

// ------------------------------------------------------------------ crying patterns

/** When the baby cries, how long, why it seems to be, and how it is changing. */
@Composable
fun CryPatternsScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    var days by remember { mutableIntStateOf(14) }
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(days) {
        data = null
        runCatching { AppState.api!!.cryPatterns(ui.babyId, days, AppState.lang) }.onSuccess { data = it }.onFailure { error = it.message }
    }
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.cry_patterns), onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            PeriodChips(listOf(7, 14, 30), days) { days = it }
            val d = data
            if (d == null) { if (error == null) CircularProgressIndicator() else Text(error!!, color = Danger); return@Column }
            Findings(d.optJSONArray("insights")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
                BotAvatarType.PUDDLE, Color(0xFFD95E38))
            val ep = d.optJSONObject("episodes") ?: JSONObject()
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat(stringResource(R.string.cp_per_day), fmt(ep.num("per_day")), Modifier.weight(1f))
                Stat(stringResource(R.string.cp_avg_len), stringResource(R.string.cp_min, fmt(ep.num("avg_min"))), Modifier.weight(1f))
                Stat(stringResource(R.string.cp_night), "${((d.num("night_share") ?: 0.0) * 100).toInt()}%", Modifier.weight(1f), SleepIndigo)
            }
            SectionTitle(stringResource(R.string.cp_by_hour))
            val byHour = d.optJSONArray("by_hour").objects().map { it.num("avg_min") }
            val peak = d.optJSONObject("peak")
            val ps = peak?.optInt("start") ?: -1
            Bars(byHour, { it == ps || it == (ps + 1) % 24 },
                listOf(0 to "12a", 6 to "6a", 12 to "12p", 18 to "6p"), stringResource(R.string.cp_by_hour))
            SectionTitle(stringResource(R.string.cp_reasons))
            val reasons = d.optJSONArray("reasons").objects().sortedByDescending { it.optInt("count") }
            if (reasons.isEmpty()) Text(stringResource(R.string.cp_none), color = Muted)
            reasons.forEach { r -> ReasonRow(r.optString("label"), r.optDouble("share"), r.optInt("count")) }
            SectionTitle(stringResource(R.string.cp_daily))
            val daily = d.optJSONArray("daily").objects()
            Bars(daily.map { it.num("cry_min") }, { it == daily.lastIndex }, listOf(0 to daily.firstOrNull()?.optString("date")?.takeLast(5).orEmpty(),
                daily.lastIndex to daily.lastOrNull()?.optString("date")?.takeLast(5).orEmpty()), stringResource(R.string.cp_daily), SleepIndigo, 110)
        }
    }
}

@Composable
private fun ReasonRow(label: String, share: Double, count: Int) {
    val (name, color) = when (label) {
        "hungry" -> R.string.r_hungry to Orange
        "tired" -> R.string.r_tired to SleepIndigo
        "discomfort" -> R.string.r_discomfort to Warn
        "pain" -> R.string.r_pain to Danger
        "attention" -> R.string.r_attention to CalmGreen
        else -> R.string.r_unknown to Muted
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(name), style = MaterialTheme.typography.titleSmall, modifier = Modifier.width(120.dp), maxLines = 1)
        LinearProgressIndicator(progress = { share.toFloat() }, color = color, trackColor = color.copy(alpha = 0.15f),
            modifier = Modifier.weight(1f).height(12.dp).clip(CircleShape))
        Text("${(share * 100).toInt()}% · $count", style = MaterialTheme.typography.labelLarge, color = Muted, modifier = Modifier.width(72.dp))
    }
}

// ------------------------------------------------------------------ doctor & medicines

/** Everything for the doctor in one place: the period at a glance, medicines and how well they were given,
 * temperatures and symptoms, crying, records, and sharing the report. */
@Composable
fun DoctorReportScreen(nav: Navigator, onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var days by remember { mutableIntStateOf(7) }
    var trends by remember { mutableStateOf<JSONObject?>(null) }
    var adherence by remember { mutableStateOf<JSONObject?>(null) }
    var summary by remember { mutableStateOf<JSONObject?>(null) }
    var profile by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Unit) {
        summary = runCatching { AppState.api!!.doctorSummary(ui.babyId) }.getOrNull()
        profile = runCatching { AppState.api!!.healthProfile(ui.babyId) }.getOrNull()
    }
    LaunchedEffect(days) {
        trends = runCatching { AppState.api!!.trends(ui.babyId, days) }.getOrNull()
        adherence = runCatching { AppState.api!!.adherence(ui.babyId, days) }.getOrNull()
    }
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.doctor_report), onBack) {
            NoemaMascot(BotAvatarType.PILL, listOf(stringResource(R.string.mq_health_9), stringResource(R.string.mq_health_1)), size = 34.dp, color = CalmGreen)
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // The doctor, with a call button.
            val doctor = profile?.optString("doctor_name")?.takeIf { it.isNotBlank() && it != "null" }
            val phone = profile?.optString("doctor_phone")?.takeIf { it.isNotBlank() && it != "null" }
            if (doctor != null) Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.MedicalServices, null, tint = OrangeText, modifier = Modifier.size(36.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.dr_doctor), style = MaterialTheme.typography.labelLarge, color = Muted)
                        Text(doctor, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    if (phone != null) androidx.compose.material3.FilledTonalButton(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + phone.replace(" ", "")))) }
                    }) { Icon(Icons.Filled.Call, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.dr_call)) }
                }
            }
            PeriodChips(listOf(7, 30), days) { days = it }
            // The period at a glance.
            val t = trends?.optJSONArray("days").objects()
            fun avgOf(key: String) = t.mapNotNull { it.num(key) }.takeIf { it.isNotEmpty() }?.average()
            fun perDay(key: String) = t.filter { (it.num("monitored_h") ?: 0.0) >= 2 || it.optInt(key) > 0 }.map { it.optDouble(key, 0.0) }
                .takeIf { it.isNotEmpty() }?.average()
            SectionTitle(stringResource(R.string.dr_summary, days))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat(stringResource(R.string.dr_sleep), stringResource(R.string.dr_hours, fmt(avgOf("sleep_h")?.let { Math.round(it * 10) / 10.0 })), Modifier.weight(1f), SleepIndigo)
                Stat(stringResource(R.string.dr_feeds), fmt(perDay("feeds")?.let { Math.round(it * 10) / 10.0 }), Modifier.weight(1f), OrangeText)
                Stat(stringResource(R.string.dr_cry), stringResource(R.string.cp_min, fmt(avgOf("cry_min")?.let { Math.round(it).toDouble() })), Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val maxTemp = t.mapNotNull { it.num("temp_max") }.maxOrNull()
                Stat(stringResource(R.string.dr_wet), fmt(perDay("wet")?.let { Math.round(it * 10) / 10.0 }), Modifier.weight(1f), CalmGreen)
                Stat(stringResource(R.string.dr_maxtemp), maxTemp?.let { "%.1f °C".format(it) } ?: "–", Modifier.weight(1f),
                    if ((maxTemp ?: 0.0) >= 38.0) Danger else Ink)
                Stat(stringResource(R.string.dr_alerts), "${t.sumOf { it.optInt("urgent_alerts") }}", Modifier.weight(1f), Warn)
            }
            // Medicines: how well they were given, then today's doses.
            SectionTitle(stringResource(R.string.dr_adherence))
            val meds = adherence?.optJSONArray("medicines").objects()
            if (meds.isEmpty()) Text(stringResource(R.string.dr_none), color = Muted)
            meds.forEach { m -> AdherenceRow(m) }
            DosesCard(ui)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LinkTile(stringResource(R.string.medicines), Icons.Filled.Medication, Modifier.weight(1f)) { nav.go(Screen.Medicines) }
                LinkTile(stringResource(R.string.cry_patterns), Icons.Filled.GraphicEq, Modifier.weight(1f)) { nav.go(Screen.CryPatterns) }
            }
            // Temperatures and symptoms (with the parents' notes).
            SectionTitle(stringResource(R.string.dr_health_log))
            val logs = summary?.optJSONArray("health_logs").objects()
            if (logs.isEmpty()) Text(stringResource(R.string.dr_none), color = Muted)
            logs.take(12).forEach { HealthLogRow(it) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LinkTile(stringResource(R.string.vaccines), Icons.Filled.Vaccines, Modifier.weight(1f)) { nav.go(Screen.Vaccines) }
                LinkTile(stringResource(R.string.growth), Icons.Filled.MonitorWeight, Modifier.weight(1f)) { nav.go(Screen.Growth) }
            }
            if (ui.can("view_reports")) ReportShareCard()
        }
    }
}

@Composable
private fun AdherenceRow(m: JSONObject) {
    val rate = m.num("rate")
    val color = when { rate == null -> Muted; rate >= 0.9 -> Ok; rate >= 0.7 -> Warn; else -> Danger }
    Card(colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.optString("name"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(rate?.let { "${(it * 100).toInt()}%" } ?: "–", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold, color = color)
            }
            LinearProgressIndicator(progress = { (rate ?: 0.0).toFloat() }, color = color, trackColor = color.copy(alpha = 0.15f),
                modifier = Modifier.fillMaxWidth().height(10.dp).clip(CircleShape))
            Text(stringResource(R.string.dr_given_of, m.optInt("given"), m.optInt("planned")) +
                (if (m.optInt("missed") > 0) " · " + stringResource(R.string.dr_missed, m.optInt("missed")) else ""),
                style = MaterialTheme.typography.labelLarge, color = Muted)
        }
    }
}

@Composable
private fun HealthLogRow(x: JSONObject) {
    val temp = x.num("celsius")
    val title = temp?.let { "%.1f °C".format(it) } ?: when (x.optString("symptom")) {
        "fever" -> stringResource(R.string.sym_fever_short)
        "other" -> stringResource(R.string.sym_note_short)
        else -> x.optString("symptom").replace('_', ' ')
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Paper).padding(12.dp),
        verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.padding(top = 6.dp).size(10.dp).clip(CircleShape).background(if ((temp ?: 0.0) >= 38.0) Danger else if (temp != null) Ok else Orange))
        Column(Modifier.weight(1f)) {
            Row {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(x.optString("ts").let { java.time.OffsetDateTime.parse(it).atZoneSameInstant(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("d MMM")) } + " · " + localTime(x.optString("ts")),
                    style = MaterialTheme.typography.labelMedium, color = Muted)
            }
            x.optString("note").takeIf { it.isNotBlank() && it != "null" }?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Muted) }
        }
    }
}

@Composable
private fun LinkTile(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = MaterialTheme.shapes.large, modifier = modifier.heightIn(min = 64.dp)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = OrangeText)
            Spacer(Modifier.width(10.dp))
            Text(label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 2)
            Icon(Icons.Filled.ChevronRight, null, tint = Muted)
        }
    }
}
