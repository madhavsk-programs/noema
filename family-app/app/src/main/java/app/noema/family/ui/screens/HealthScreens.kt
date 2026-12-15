package app.noema.family.ui.screens

import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MedicalServices
import android.app.DatePickerDialog
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sick
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.Emergency
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.MonitorWeight
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Vaccines
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.push.LockCard
import app.noema.family.ui.Danger
import app.noema.family.ui.Ink
import app.noema.family.ui.Muted
import app.noema.family.ui.Navigator
import app.noema.family.ui.Ok
import app.noema.family.ui.Orange
import app.noema.family.ui.OrangeText
import app.noema.family.ui.CalmGreen
import app.noema.family.ui.Paper
import app.noema.family.ui.Screen
import app.noema.family.ui.Warn
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.BigButton
import app.noema.family.ui.components.FamilyPhoto
import app.noema.family.ui.components.SecondaryButton
import app.noema.family.ui.components.SectionTitle
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale

private fun JSONObject.s(key: String) = optString(key).takeIf { it.isNotBlank() && it != "null" }
private fun JSONArray?.strings() = this?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

// ------------------------------------------------------------------ hub

/** Parents' health hub: medicines, temperature and symptoms, vaccines, growth, milestones, emergency card. */
@Composable
fun HealthScreen(nav: Navigator, onBack: (() -> Unit)?) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var sheet by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<String?>(null) }
    fun log(p: JSONObject, label: String) = scope.launch {
        runCatching { AppState.logCare(p); AppState.refresh() }.onSuccess { done = context.getString(R.string.logged, label) }
        sheet = null
    }
    val healthMascot: @Composable () -> Unit = {
        NoemaMascot(
            type = BotAvatarType.PILL,
            messages = listOf(stringResource(R.string.mq_health_1), stringResource(R.string.mq_health_2)),
            size = 34.dp,
            color = CalmGreen,
        )
    }
    Column(Modifier.fillMaxSize()) {
        if (onBack != null) BackBar(stringResource(R.string.health), onBack, mascot = healthMascot)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // The medical area's two front doors: everything for the doctor, and how the crying is going.
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FrontDoor(stringResource(R.string.doctor_report), stringResource(R.string.doctor_report_sub), Icons.Filled.MedicalServices,
                    MaterialTheme.colorScheme.primaryContainer, Modifier.weight(1f)) { nav.go(Screen.DoctorReport) }
                if (ui.can("view_readings")) FrontDoor(stringResource(R.string.cry_patterns), stringResource(R.string.cry_patterns_sub),
                    Icons.Filled.GraphicEq, Color(0xFFE8EAF6), Modifier.weight(1f)) { nav.go(Screen.CryPatterns) }
            }
            HubButton(
                label = stringResource(R.string.medicines),
                icon = Icons.Filled.Medication,
                trailing = if (onBack == null) healthMascot else null,
            ) { nav.go(Screen.Medicines) }
            DosesCard(ui)
            SectionTitle(stringResource(R.string.log_health))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HubTile(stringResource(R.string.tile_temperature), Icons.Filled.Thermostat, Modifier.weight(1f)) { sheet = "temp" }
                HubTile(stringResource(R.string.tile_symptom), Icons.Filled.Sick, Modifier.weight(1f)) { sheet = "symptom" }
            }
            done?.let { Text(it, color = Ok, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            AlertList(ui.openAlerts.filter { it.optString("category").startsWith("health:") || it.optString("category").startsWith("medicine:") })
            SectionTitle(stringResource(R.string.records))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HubTile(stringResource(R.string.vaccines), Icons.Filled.Vaccines, Modifier.weight(1f)) { nav.go(Screen.Vaccines) }
                HubTile(stringResource(R.string.growth), Icons.Filled.MonitorWeight, Modifier.weight(1f)) { nav.go(Screen.Growth) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HubTile(stringResource(R.string.milestones), Icons.Filled.ChildCare, Modifier.weight(1f)) { nav.go(Screen.Milestones) }
                HubTile(stringResource(R.string.emergency_card), Icons.Filled.Emergency, Modifier.weight(1f)) { nav.go(Screen.EmergencyCard) }
            }
        }
    }
    when (sheet) {
        "temp" -> TemperatureDialog({ sheet = null }, ::log)
        "symptom" -> SymptomDialog({ sheet = null }, ::log)
    }
}

/** The pre-visit report: share the PDF (WhatsApp, email…) or a link that works for 7 days. */
@Composable
internal fun ReportShareCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun sharePdf(days: Int) = scope.launch {
        busy = true
        error = null
        runCatching {
            val pdf = AppState.api!!.reportPdf(AppState.ui.value.babyId, days)
            val dir = java.io.File(context.cacheDir, "reports").apply { mkdirs() }
            val file = java.io.File(dir, "NOEMA-${AppState.ui.value.babyName}-${days}d.pdf").apply { writeBytes(pdf) }
            val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".photos", file)
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/pdf")
                .putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TEXT, context.getString(R.string.report_message, AppState.ui.value.babyName))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), context.getString(R.string.share_report)))
        }.onFailure { error = it.message }
        busy = false
    }
    fun shareLink() = scope.launch {
        runCatching { AppState.api!!.shareReport(AppState.ui.value.babyId, 7).getString("url") }
            .onSuccess { url ->
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, context.getString(R.string.report_link_message, AppState.ui.value.babyName, url)),
                    context.getString(R.string.share_report)))
            }.onFailure { error = it.message }
    }
    Card(colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.report_for_doctor), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton(stringResource(R.string.share_7_days), { sharePdf(7) }, Modifier.weight(1f), enabled = !busy)
                SecondaryButton(stringResource(R.string.share_30_days), { sharePdf(30) }, Modifier.weight(1f), enabled = !busy)
            }
            SecondaryButton(stringResource(R.string.share_link), { shareLink() }, Modifier.fillMaxWidth(), enabled = !busy)
            if (busy) CircularProgressIndicator()
            error?.let { Text(it, color = Danger) }
        }
    }
}

/** A big entry card at the top of Health. */
@Composable
private fun FrontDoor(title: String, sub: String, icon: ImageVector, color: Color, modifier: Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, shape = MaterialTheme.shapes.extraLarge, colors = CardDefaults.cardColors(containerColor = color),
        modifier = modifier.heightIn(min = 132.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, tint = OrangeText, modifier = Modifier.size(36.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, color = Ink)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 2)
        }
    }
}

/** A square-ish tonal tile with a big icon: one tap into a health record. */
@Composable
private fun HubTile(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, shape = MaterialTheme.shapes.extraLarge, modifier = modifier.heightIn(min = 108.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null, tint = OrangeText, modifier = Modifier.size(36.dp))
            Text(label, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun HubButton(label: String, icon: ImageVector, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = OrangeText, modifier = Modifier.size(32.dp))
            Spacer(Modifier.width(12.dp))
            Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            trailing?.invoke()
        }
    }
}

// ------------------------------------------------------------------ temperature and symptoms

/** Temperature with big − / + steps (no typing needed), and how it was measured. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TemperatureDialog(onDismiss: () -> Unit, onLog: (JSONObject, String) -> Unit) {
    var c by remember { mutableStateOf(37.0) }
    var method by remember { mutableStateOf("armpit") }
    val label = String.format(Locale.US, "%.1f °C", c)
    val f = String.format(Locale.US, "%.1f °F", c * 9 / 5 + 32)
    ChoiceDialog(stringResource(R.string.tile_temperature), onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BigChoice("−") { c = ((c - 0.1) * 10).let { Math.round(it) / 10.0 }.coerceAtLeast(34.0) }
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold,
                    color = if (c >= 38.0) Danger else Ink)
                Text(f, color = Muted)
            }
            BigChoice("+") { c = ((c + 0.1) * 10).let { Math.round(it) / 10.0 }.coerceAtMost(42.5) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("armpit" to R.string.m_armpit, "forehead" to R.string.m_forehead, "ear" to R.string.m_ear).forEach { (k, l) ->
                FilterChip(method == k, { method = k }, { Text(stringResource(l)) }, Modifier.heightIn(min = 48.dp))
            }
        }
        if (c >= 38.0) Text(stringResource(R.string.fever_hint), color = Danger, fontWeight = FontWeight.SemiBold)
        BigButton(stringResource(R.string.save), {
            onLog(JSONObject().put("kind", "temperature").put("celsius", c).put("method", method), label)
        }, Modifier.fillMaxWidth())
    }
}

/** One tap per symptom, with an optional photo (e.g. of a rash). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SymptomDialog(onDismiss: () -> Unit, onLog: (JSONObject, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var photo by remember { mutableStateOf<ByteArray?>(null) }
    var busy by remember { mutableStateOf(false) }
    val symptoms = listOf("vomit" to R.string.sym_vomit, "loose_motion" to R.string.sym_loose, "rash" to R.string.sym_rash,
        "runny_nose" to R.string.sym_nose, "cough" to R.string.sym_cough, "not_feeding" to R.string.sym_not_feeding,
        "breathing" to R.string.sym_breathing, "other" to R.string.sym_other)
    ChoiceDialog(stringResource(R.string.tile_symptom), onDismiss) {
        if (photo == null) PhotoButtons { photo = it } else Text(stringResource(R.string.photo_added), color = Ok, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.symptom_tap))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            symptoms.forEach { (key, l) ->
                val t = stringResource(l)
                BigChoice(t) {
                    if (busy) return@BigChoice
                    busy = true
                    scope.launch {
                        val id = photo?.let { runCatching { AppState.api!!.uploadPhoto(AppState.ui.value.babyId, it, "symptom") }.getOrNull() }
                        onLog(JSONObject().put("kind", "symptom").put("symptom", key).apply { id?.let { put("photo_id", it) } }, t)
                        busy = false
                    }
                }
            }
        }
        Text(stringResource(R.string.breathing_hint), color = Danger)
    }
}

// ------------------------------------------------------------------ vaccines

@Composable
fun VaccinesScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var marking by remember { mutableStateOf<JSONObject?>(null) }
    suspend fun reload() { data = runCatching { AppState.api!!.vaccines(ui.babyId) }.getOrNull() }
    LaunchedEffect(Unit) { reload() }
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.vaccines), onBack) {
            NoemaMascot(
                type = BotAvatarType.DROP,
                messages = listOf(stringResource(R.string.mq_health_3), stringResource(R.string.mq_health_4)),
                size = 34.dp,
            )
        }
        val d = data
        if (d == null) { CircularProgressIndicator(Modifier.padding(24.dp)); return@Column }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            d.s("next_visit")?.let { Text(stringResource(R.string.next_visit, it, d.optString("next_due")),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
            val items = d.optJSONArray("items") ?: JSONArray()
            var lastVisit = ""
            for (i in 0 until items.length()) {
                val v = items.getJSONObject(i)
                if (v.optString("visit") != lastVisit) {
                    lastVisit = v.optString("visit")
                    Text("$lastVisit · ${v.optString("due")}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 12.dp).semantics { heading() })
                }
                val status = v.optString("status")
                val (color, label) = when (status) {
                    "given" -> Ok to stringResource(R.string.v_given, v.optString("given_on"))
                    "overdue" -> Danger to stringResource(R.string.v_overdue)
                    "due" -> OrangeText to stringResource(R.string.v_due)
                    "soon" -> Warn to stringResource(R.string.v_soon)
                    else -> Muted to stringResource(R.string.v_upcoming)
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.mark_given)) { if (ui.can("write_care_logs")) marking = v }
                    .semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                    Text(v.optString("name"), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Text(label, color = color, fontWeight = FontWeight.SemiBold)
                }
            }
            Text(d.optString("source"), color = Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
        }
    }
    marking?.let { v ->
        var date by remember(v) { mutableStateOf(v.s("given_on") ?: LocalDate.now().toString()) }
        var photo by remember(v) { mutableStateOf<ByteArray?>(null) }
        AlertDialog(
            onDismissRequest = { marking = null },
            title = { Text(v.optString("name"), fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(stringResource(R.string.given_on_date, date), {
                        val dt = LocalDate.parse(date)
                        DatePickerDialog(context, { _, y, m, dd -> date = LocalDate.of(y, m + 1, dd).toString() },
                            dt.year, dt.monthValue - 1, dt.dayOfMonth).show()
                    }, Modifier.fillMaxWidth())
                    v.s("photo_id")?.let { FamilyPhoto(it, stringResource(R.string.certificate), Modifier.fillMaxWidth().height(160.dp)) }
                    if (photo == null) { Text(stringResource(R.string.certificate_photo)); PhotoButtons { photo = it } }
                    else Text(stringResource(R.string.photo_added), color = Ok)
                }
            },
            confirmButton = {
                BigButton(stringResource(R.string.mark_given), {
                    scope.launch {
                        runCatching {
                            val id = photo?.let { AppState.api!!.uploadPhoto(ui.babyId, it, "vaccine") }
                            AppState.api!!.markVaccine(ui.babyId, v.optString("code"),
                                JSONObject().put("given_on", date).apply { (id ?: v.s("photo_id"))?.let { put("photo_id", it) } })
                        }
                        marking = null
                        reload()
                    }
                })
            },
            dismissButton = {
                Row {
                    if (v.optString("status") == "given") TextButton(onClick = {
                        scope.launch { runCatching { AppState.api!!.unmarkVaccine(ui.babyId, v.optString("code")) }; marking = null; reload() }
                    }) { Text(stringResource(R.string.not_given)) }
                    TextButton(onClick = { marking = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }
}

// ------------------------------------------------------------------ growth

/** WHO growth chart: percentile curves (3rd-97th) with the baby's measurements, plus the numbers as text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GrowthScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var measure by remember { mutableStateOf("weight") }
    var adding by remember { mutableStateOf(false) }
    suspend fun reload() { data = runCatching { AppState.api!!.growth(ui.babyId) }.getOrNull() }
    LaunchedEffect(Unit) { reload() }
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.growth), onBack) {
            NoemaMascot(
                type = BotAvatarType.PEBBLE,
                messages = listOf(stringResource(R.string.mq_health_5), stringResource(R.string.mq_health_6)),
                size = 34.dp,
                color = Orange,
            )
        }
        val d = data
        if (d == null) { CircularProgressIndicator(Modifier.padding(24.dp)); return@Column }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("weight" to R.string.weight, "length" to R.string.length, "head" to R.string.head).forEach { (k, l) ->
                    FilterChip(measure == k, { measure = k }, { Text(stringResource(l)) }, Modifier.heightIn(min = 48.dp))
                }
            }
            val unit = d.optJSONObject("units")?.optString(measure) ?: ""
            val points = d.optJSONArray("points") ?: JSONArray()
            val latest = (points.length() - 1 downTo 0).map { points.getJSONObject(it) }.firstOrNull { !it.isNull(measure) }
            val summary = latest?.let {
                stringResource(R.string.growth_latest, it.optDouble(measure).toString(), unit, it.optDouble("${measure}_percentile").toInt(), it.optString("date"))
            } ?: stringResource(R.string.no_measurements)
            GrowthChart(d.optJSONObject("curves")?.optJSONArray(measure) ?: JSONArray(), points, measure, summary,
                Modifier.fillMaxWidth().height(260.dp))
            Text(summary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.growth_legend), color = Muted)
            BigButton(stringResource(R.string.add_measurement), { adding = true }, Modifier.fillMaxWidth())
            SectionTitle(stringResource(R.string.measurements))
            for (i in points.length() - 1 downTo 0) {
                val p = points.getJSONObject(i)
                if (p.isNull(measure)) continue
                Text("${p.optString("date")}: ${p.optDouble(measure)} $unit · " +
                    stringResource(R.string.percentile_n, p.optDouble("${measure}_percentile").toInt()) +
                    (p.s("note")?.let { " · $it" } ?: ""))
            }
            Text(d.optString("source"), color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (adding) {
        var w by remember { mutableStateOf("") }
        var h by remember { mutableStateOf("") }
        var hc by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(stringResource(R.string.add_measurement), fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(Triple(w, R.string.weight_kg) { v: String -> w = v }, Triple(h, R.string.length_cm) { v: String -> h = v },
                        Triple(hc, R.string.head_cm) { v: String -> hc = v }).forEach { (value, label, set) ->
                        OutlinedTextField(value, set, label = { Text(stringResource(label)) }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                BigButton(stringResource(R.string.save), {
                    val p = JSONObject().put("kind", "growth")
                    w.replace(',', '.').toDoubleOrNull()?.let { p.put("weight_kg", it) }
                    h.replace(',', '.').toDoubleOrNull()?.let { p.put("height_cm", it) }
                    hc.replace(',', '.').toDoubleOrNull()?.let { p.put("head_cm", it) }
                    scope.launch { runCatching { AppState.logCare(p) }; adding = false; reload() }
                }, enabled = listOf(w, h, hc).any { it.replace(',', '.').toDoubleOrNull() != null })
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun GrowthChart(curves: JSONArray, points: JSONArray, measure: String, description: String, modifier: Modifier) {
    if (curves.length() == 0) return
    val keys = listOf("p3", "p15", "p50", "p85", "p97")
    val all = (0 until curves.length()).flatMap { i -> keys.map { curves.getJSONObject(i).optDouble(it) } }
    val pts = (0 until points.length()).map { points.getJSONObject(it) }.filter { !it.isNull(measure) && it.optDouble("age_months") <= 24 }
    val lo = (all + pts.map { it.optDouble(measure) }).min()
    val hi = (all + pts.map { it.optDouble(measure) }).max()
    val maxMonth = maxOf(12.0, (pts.maxOfOrNull { it.optDouble("age_months") } ?: 0.0) + 3).coerceAtMost(24.0)
    Canvas(modifier.semantics { contentDescription = description }) {
        val pad = 8f
        fun x(m: Double) = (pad + (size.width - 2 * pad) * (m / maxMonth)).toFloat()
        fun y(v: Double) = (size.height - pad - (size.height - 2 * pad) * ((v - lo) / (hi - lo))).toFloat()
        for (m in 0..maxMonth.toInt() step 3) drawLine(Color(0xFFE6DED2), Offset(x(m.toDouble()), 0f), Offset(x(m.toDouble()), size.height), 2f)
        keys.forEach { k ->
            val path = Path()
            var started = false
            for (i in 0 until curves.length()) {
                val c = curves.getJSONObject(i)
                val m = c.optDouble("month")
                if (m > maxMonth) break
                if (!started) { path.moveTo(x(m), y(c.optDouble(k))); started = true } else path.lineTo(x(m), y(c.optDouble(k)))
            }
            drawPath(path, if (k == "p50") Ok else if (k == "p3" || k == "p97") Danger.copy(alpha = 0.6f) else Muted.copy(alpha = 0.5f),
                style = Stroke(width = if (k == "p50") 5f else 3f))
        }
        var prev: Offset? = null
        pts.forEach { p ->
            val o = Offset(x(p.optDouble("age_months")), y(p.optDouble(measure)))
            prev?.let { drawLine(Ink, it, o, 4f) }
            drawCircle(Orange, 10f, o)
            drawCircle(Ink, 10f, o, style = Stroke(3f))
            prev = o
        }
    }
}

// ------------------------------------------------------------------ milestones

@Composable
fun MilestonesScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<JSONObject?>(null) }
    suspend fun reload() { data = runCatching { AppState.api!!.milestones(ui.babyId) }.getOrNull() }
    LaunchedEffect(Unit) { reload() }
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.milestones), onBack) {
            NoemaMascot(
                type = BotAvatarType.STAR,
                messages = listOf(stringResource(R.string.mq_health_7), stringResource(R.string.mq_health_8)),
                size = 34.dp,
            )
        }
        val d = data
        if (d == null) { CircularProgressIndicator(Modifier.padding(24.dp)); return@Column }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.age_months_now, d.optDouble("age_months").toString()), style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold)
            val flagged = d.optJSONArray("talk_to_doctor").strings()
            if (flagged.isNotEmpty()) Card(colors = CardDefaults.cardColors(containerColor = Paper),
                border = androidx.compose.foundation.BorderStroke(2.dp, Warn), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text(stringResource(R.string.talk_to_doctor_about), fontWeight = FontWeight.Bold, color = Warn)
                    flagged.forEach { Text("• $it") }
                }
            }
            val items = d.optJSONArray("items") ?: JSONArray()
            var band = -1
            for (i in 0 until items.length()) {
                val it = items.getJSONObject(i)
                if (it.optInt("band_months") != band) {
                    band = it.optInt("band_months")
                    Text(stringResource(R.string.by_months, band), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 12.dp).semantics { heading() })
                }
                val done = it.optString("status") == "done"
                val flag = it.optString("status") == "talk_to_doctor"
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Checkbox) {
                    if (!ui.can("write_care_logs")) return@clickable
                    scope.launch {
                        runCatching {
                            if (done) AppState.api!!.unmarkMilestone(ui.babyId, it.optString("code"))
                            else AppState.api!!.markMilestone(ui.babyId, it.optString("code"))
                        }
                        reload()
                    }
                }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(done, null)
                    Column(Modifier.weight(1f)) {
                        Text(it.optString("text"), style = MaterialTheme.typography.bodyLarge)
                        if (done) Text(stringResource(R.string.seen_on, it.optString("achieved_on")), color = Ok)
                        if (flag) Text(stringResource(R.string.mention_to_doctor), color = Warn, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Text(d.optString("note"), color = Muted, modifier = Modifier.padding(top = 12.dp))
            Text(d.optString("source"), color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

// ------------------------------------------------------------------ emergency card

/** Big, plain card for anyone helping in an emergency; call buttons; optional lock-screen copy. */
@Composable
fun EmergencyCardScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var card by remember { mutableStateOf<JSONObject?>(null) }
    var editing by remember { mutableStateOf(false) }
    var onLock by remember { mutableStateOf(AppState.session.lockCard) }
    suspend fun reload() {
        card = runCatching { AppState.api!!.emergencyCard(ui.babyId) }.getOrNull()
        card?.let { if (AppState.session.lockCard) LockCard.show(context, it) }
    }
    LaunchedEffect(Unit) { reload() }
    fun dial(number: String) = context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + number.filter { it.isDigit() || it == '+' })))
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.emergency_card), onBack) {
            NoemaMascot(
                type = BotAvatarType.SQUARE,
                messages = listOf(stringResource(R.string.mq_health_9), stringResource(R.string.mq_health_10)),
                size = 34.dp,
                paused = true,
            )
        }
        val c = card
        if (c == null) { CircularProgressIndicator(Modifier.padding(24.dp)); return@Column }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Card(colors = CardDefaults.cardColors(containerColor = Paper), border = androidx.compose.foundation.BorderStroke(3.dp, Danger),
                modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.card_title, c.optString("name")), style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.ExtraBold, color = Danger)
                    LockCard.text(context, c).lines().forEach { Text(it, style = MaterialTheme.typography.bodyLarge) }
                }
            }
            BigButton(stringResource(R.string.call_112), { dial("112") }, Modifier.fillMaxWidth(), icon = Icons.Filled.Call)
            SecondaryButton(stringResource(R.string.nearest_hospital), {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode("children's hospital"))))
            }, Modifier.fillMaxWidth())
            c.s("doctor_phone")?.let { SecondaryButton(stringResource(R.string.call_doctor), { dial(it) }, Modifier.fillMaxWidth(), icon = Icons.Filled.Call) }
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.show_on_lock_screen), fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.show_on_lock_screen_hint), color = Muted)
                }
                Switch(onLock, {
                    onLock = it
                    AppState.session.lockCard = it
                    if (it) LockCard.show(context, c) else LockCard.hide(context)
                })
            }
            if (ui.can("manage_medicines")) SecondaryButton(stringResource(R.string.edit_card), { editing = true }, Modifier.fillMaxWidth())
        }
    }
    if (editing) ProfileEditor(onDismiss = { editing = false }) { body ->
        scope.launch { runCatching { AppState.api!!.putHealthProfile(ui.babyId, body) }; editing = false; reload() }
    }
}

@Composable
private fun ProfileEditor(onDismiss: () -> Unit, onSave: (JSONObject) -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    var loaded by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Unit) { loaded = runCatching { AppState.api!!.healthProfile(ui.babyId) }.getOrNull() ?: JSONObject() }
    val p = loaded ?: return
    var blood by remember { mutableStateOf(p.s("blood_group") ?: "") }
    var allergies by remember { mutableStateOf(p.optJSONArray("allergies").strings().joinToString(", ")) }
    var conditions by remember { mutableStateOf(p.optJSONArray("conditions").strings().joinToString(", ")) }
    var doctor by remember { mutableStateOf(p.s("doctor_name") ?: "") }
    var phone by remember { mutableStateOf(p.s("doctor_phone") ?: "") }
    var hospital by remember { mutableStateOf(p.s("hospital") ?: "") }
    val contactsArr = p.optJSONArray("contacts") ?: JSONArray()
    var contacts by remember { mutableStateOf((0 until contactsArr.length()).joinToString("\n") {
        contactsArr.getJSONObject(it).let { c -> "${c.optString("name")}: ${c.optString("phone")}" } }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_card), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(blood, { blood = it.take(5) }, label = { Text(stringResource(R.string.blood_group)) }, singleLine = true)
                OutlinedTextField(allergies, { allergies = it }, label = { Text(stringResource(R.string.allergies_comma)) })
                OutlinedTextField(conditions, { conditions = it }, label = { Text(stringResource(R.string.conditions_comma)) })
                OutlinedTextField(doctor, { doctor = it }, label = { Text(stringResource(R.string.doctor_name)) }, singleLine = true)
                OutlinedTextField(phone, { phone = it }, label = { Text(stringResource(R.string.doctor_phone)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
                OutlinedTextField(hospital, { hospital = it }, label = { Text(stringResource(R.string.hospital)) })
                OutlinedTextField(contacts, { contacts = it }, label = { Text(stringResource(R.string.contacts_lines)) }, minLines = 2)
            }
        },
        confirmButton = {
            BigButton(stringResource(R.string.save), {
                fun split(s: String) = JSONArray(s.split(',').map { it.trim() }.filter { it.isNotEmpty() })
                val cs = JSONArray(contacts.lines().mapNotNull { line ->
                    val i = line.lastIndexOf(':')
                    if (i <= 0) null else JSONObject().put("name", line.take(i).trim()).put("phone", line.drop(i + 1).trim())
                }.filter { it.optString("name").isNotEmpty() && it.optString("phone").length >= 3 })
                onSave(JSONObject().put("blood_group", blood.trim().ifBlank { JSONObject.NULL }).put("allergies", split(allergies))
                    .put("conditions", split(conditions)).put("doctor_name", doctor.trim().ifBlank { JSONObject.NULL })
                    .put("doctor_phone", phone.trim().ifBlank { JSONObject.NULL }).put("hospital", hospital.trim().ifBlank { JSONObject.NULL })
                    .put("contacts", cs))
            })
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
