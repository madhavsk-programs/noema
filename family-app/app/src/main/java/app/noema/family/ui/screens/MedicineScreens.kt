package app.noema.family.ui.screens

import androidx.compose.foundation.layout.widthIn
import android.app.TimePickerDialog
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noema.family.R
import app.noema.family.data.ApiException
import app.noema.family.data.AppState
import app.noema.family.data.UiData
import app.noema.family.push.Speaker
import app.noema.family.ui.Danger
import app.noema.family.ui.Ink
import app.noema.family.ui.Muted
import app.noema.family.ui.Ok
import app.noema.family.ui.Orange
import app.noema.family.ui.OrangeText
import app.noema.family.ui.Paper
import app.noema.family.ui.Warn
import app.noema.family.ui.botavatars.BotAvatarState
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.BigButton
import app.noema.family.ui.components.FamilyPhoto
import app.noema.family.ui.components.SecondaryButton
import app.noema.family.ui.components.SectionTitle
import app.noema.family.ui.components.localTime
import app.noema.family.ui.components.rememberPhotoSource
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private fun JSONObject.str(key: String) = optString(key).takeIf { it.isNotBlank() && it != "null" }
private fun num(x: Double) = if (x % 1.0 == 0.0) x.toLong().toString() else String.format(Locale.US, "%.1f", x).trimEnd('0').trimEnd('.')

// ------------------------------------------------------------------ today's doses (caregiver and parents)

/** Today's medicines: each dose with its time and status. Tap one to give it. */
@Composable
fun DosesCard(ui: UiData) {
    if (ui.doses.isEmpty()) return
    var open by remember { mutableStateOf<JSONObject?>(null) }
    SectionTitle(stringResource(R.string.medicines_today))
    ui.doses.forEach { d ->
        val status = d.optString("status")
        val prn = d.optString("kind") == "as_needed"
        val (color, label) = when {
            prn -> (if (d.optBoolean("can_give")) Ok else Warn) to
                (if (d.optBoolean("can_give")) stringResource(R.string.can_give_now) else stringResource(R.string.not_yet))
            status == "given" -> Ok to stringResource(R.string.st_given, d.str("by")?.substringBefore(" (") ?: "")
            status == "due" -> OrangeText to stringResource(R.string.st_due)
            status == "missed" -> Danger to stringResource(R.string.st_missed)
            status == "refused" -> Danger to stringResource(R.string.st_refused)
            status == "skipped" -> Warn to stringResource(R.string.st_skipped)
            else -> Muted to stringResource(R.string.st_upcoming)
        }
        val amount = "${num(d.optDouble("amount"))} ${d.optString("unit")}"
        Card(
            onClick = { open = d },
            colors = CardDefaults.cardColors(containerColor = if (status == "due" || status == "missed") Orange.copy(alpha = 0.25f) else Paper),
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 64.dp),
        ) {
            Row(Modifier.padding(14.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                Text(if (prn) stringResource(R.string.as_needed_short) else localTime(d.optString("due")),
                    fontWeight = FontWeight.Bold, modifier = Modifier.width(88.dp))
                Column(Modifier.weight(1f)) {
                    Text(d.optString("name"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(amount, color = Muted)
                }
                // Capped, so a long "Given by …" never squeezes the medicine's name into one-word lines.
                Text(label, color = color, fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    modifier = Modifier.padding(start = 8.dp).widthIn(max = 132.dp))
            }
        }
    }
    open?.let { DoseDialog(it) { open = null } }
}

/** Give one dose: big amount, a measuring picture, read aloud, optional photo, Given / Refused / Skipped. */
@Composable
fun DoseDialog(dose: JSONObject, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var photo by remember { mutableStateOf<ByteArray?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val photos = rememberPhotoSource(1024) { photo = it }
    val prn = dose.optString("kind") == "as_needed"
    val amount = "${num(dose.optDouble("amount"))} ${dose.optString("unit")}"
    val measure = dose.optJSONObject("measure") ?: JSONObject()
    val name = dose.optString("name")
    val speech = context.getString(R.string.dose_say, name, amount) + " " + measure.optString("text")
    LaunchedEffect(Unit) { if (AppState.session.speakAlerts) Speaker.say(speech) }

    fun log(status: String) = scope.launch {
        busy = true
        error = null
        runCatching {
            val photoId = photo?.let { AppState.api!!.uploadPhoto(AppState.ui.value.babyId, it, "dose") }
            AppState.logCare(JSONObject().put("kind", "medicine").put("medicine_name", name)
                .put("medicine_id", dose.optString("medicine_id")).put("status", status)
                .put("amount", dose.optDouble("amount")).put("unit", dose.optString("unit")).apply {
                    dose.str("dose_id")?.let { put("dose_id", it) }
                    photoId?.let { put("photo_id", it) }
                })
        }.onSuccess {
            if (AppState.session.speakAlerts) Speaker.say(context.getString(R.string.logged, name))
            onDismiss()
        }.onFailure { error = it.message }
        busy = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(name, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.give_amount, amount), style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold, color = Ink)
                dose.str("strength")?.let { Text(stringResource(R.string.strength_is, it), color = Muted) }
                MeasurePicture(measure, Modifier.fillMaxWidth().height(110.dp))
                Text(measure.optString("text"), style = MaterialTheme.typography.bodyLarge)
                dose.str("instructions")?.let { Text(it, fontWeight = FontWeight.SemiBold) }
                SecondaryButton(stringResource(R.string.read_aloud), { Speaker.say(speech) }, Modifier.fillMaxWidth(),
                    icon = Icons.AutoMirrored.Filled.VolumeUp)
                if (dose.optString("status") == "given") {
                    Text(stringResource(R.string.given_at_by, localTime(dose.optString("at")), dose.str("by") ?: ""), color = Ok,
                        fontWeight = FontWeight.Bold)
                    when (dose.opt("camera_saw_adult")) {
                        true -> Text(stringResource(R.string.camera_confirms), color = Ok)
                        false -> Text(stringResource(R.string.camera_no_adult), color = Warn)
                    }
                    dose.str("photo_id")?.let { FamilyPhoto(it, stringResource(R.string.dose_photo), Modifier.fillMaxWidth().height(180.dp)) }
                    return@Column
                }
                if (prn && !dose.optBoolean("can_give")) {
                    Text(dose.optString("why_not"), color = Danger, fontWeight = FontWeight.Bold,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    Text(stringResource(R.string.ask_parent_first))
                    return@Column
                }
                if (photo == null) SecondaryButton(stringResource(R.string.add_dose_photo), photos.takePhoto, Modifier.fillMaxWidth(),
                    icon = Icons.Filled.AddAPhoto)
                else Text(stringResource(R.string.photo_added), color = Ok, fontWeight = FontWeight.Bold)
                Button(onClick = { log("given") }, enabled = !busy, modifier = Modifier.fillMaxWidth().height(64.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Color.White)) {
                    Icon(Icons.Filled.CheckCircle, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.given), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(stringResource(R.string.refused), { log("refused") }, Modifier.weight(1f), enabled = !busy)
                    SecondaryButton(stringResource(R.string.skipped), { log("skipped") }, Modifier.weight(1f), enabled = !busy)
                }
                error?.let { Text(it, color = Danger) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/**
 * Dose measuring help: draws the syringe / spoon / cup filled to the dose, the number of drops,
 * or the part of a tablet. The spoken description is the same text shown under it.
 */
@Composable
fun MeasurePicture(measure: JSONObject, modifier: Modifier = Modifier) {
    val tool = measure.optString("tool")
    val amount = measure.optDouble("amount", 0.0)
    val capacity = measure.optDouble("capacity_ml", 5.0).takeIf { it > 0 } ?: 5.0
    val desc = measure.optString("text")
    val fill = Orange
    Canvas(modifier.semantics { contentDescription = desc }) {
        val w = size.width
        val h = size.height
        val line = Stroke(width = 4f)
        when (tool) {
            "syringe" -> {
                val left = w * 0.08f
                val right = w * 0.80f
                val top = h * 0.30f
                val barrelH = h * 0.36f
                val frac = (amount / capacity).coerceIn(0.0, 1.0).toFloat()
                drawRect(fill, Offset(left, top), Size((right - left) * frac, barrelH))
                drawRect(Ink, Offset(left, top), Size(right - left, barrelH), style = line)
                drawRect(Ink, Offset(right, top + barrelH * 0.25f), Size(w * 0.06f, barrelH * 0.5f))  // nozzle side
                drawRect(Ink, Offset(left - w * 0.06f, top - h * 0.08f), Size(w * 0.03f, barrelH + h * 0.16f))  // plunger
                val steps = if (capacity <= 1) 10 else (capacity * 2).toInt()
                for (i in 0..steps) {
                    val x = left + (right - left) * i / steps
                    val long = i % 2 == 0
                    drawLine(Ink, Offset(x, top + barrelH), Offset(x, top + barrelH + if (long) h * 0.14f else h * 0.08f), 3f)
                }
                val markX = left + (right - left) * frac
                drawLine(Danger, Offset(markX, top - h * 0.18f), Offset(markX, top + barrelH + h * 0.2f), 6f)
            }
            "dropper" -> {
                val n = amount.toInt().coerceIn(1, 12)
                val r = minOf(h * 0.22f, w / (n * 2.6f))
                for (i in 0 until n) {
                    val cx = w * 0.06f + r * 1.3f + i * r * 2.6f
                    val cy = h * 0.55f
                    val p = Path().apply {
                        moveTo(cx, cy - r * 2f)
                        quadraticTo(cx + r * 1.2f, cy - r * 0.2f, cx, cy + r)
                        quadraticTo(cx - r * 1.2f, cy - r * 0.2f, cx, cy - r * 2f)
                    }
                    drawPath(p, fill)
                    drawPath(p, Ink, style = line)
                }
            }
            "spoon", "cup" -> {
                val frac = (amount / if (tool == "spoon") 5.0 else capacity).coerceIn(0.0, 1.0).toFloat()
                val left = w * 0.3f
                val cw = w * 0.4f
                val top = h * 0.08f
                val ch = h * 0.84f
                drawRoundRect(fill, Offset(left, top + ch * (1 - frac)), Size(cw, ch * frac), CornerRadius(12f))
                drawRoundRect(Ink, Offset(left, top), Size(cw, ch), CornerRadius(12f), style = line)
                drawLine(Danger, Offset(left - 20f, top + ch * (1 - frac)), Offset(left + cw + 20f, top + ch * (1 - frac)), 6f)
            }
            "tablet" -> {
                val r = h * 0.4f
                val c = Offset(w / 2, h / 2)
                val sweep = (360.0 * amount.coerceIn(0.0, 1.0)).toFloat()
                drawCircle(Color(0xFFF2EFE6), r, c)
                drawArc(fill, -90f, sweep, true, Offset(c.x - r, c.y - r), Size(r * 2, r * 2))
                drawCircle(Ink, r, c, style = line)
            }
        }
    }
}

// ------------------------------------------------------------------ medicines list (parents)

/** All medicines: scan a prescription, review flagged cards, approve, edit, stop. */
@Composable
fun MedicinesScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var meds by remember { mutableStateOf<List<JSONObject>?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var notes by remember { mutableStateOf<List<String>>(emptyList()) }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    var adding by remember { mutableStateOf(false) }
    val manage = ui.can("manage_medicines")
    suspend fun reload() {
        meds = runCatching { AppState.api!!.medicines(ui.babyId) }.getOrDefault(emptyList())
        AppState.refreshCare()
    }
    LaunchedEffect(Unit) { reload() }
    val photos = rememberPhotoSource(1800) { jpeg ->
        scope.launch {
            scanning = true
            message = null
            runCatching { AppState.api!!.scanPrescription(ui.babyId, jpeg) }
                .onSuccess { r ->
                    val n = r.optJSONArray("medicines")?.length() ?: 0
                    notes = r.optJSONArray("notes")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                    message = if (n == 0) "0" else n.toString()
                    reload()
                }
                .onFailure { e -> message = "!" + ((e as? ApiException)?.message ?: e.message) }
            scanning = false
        }
    }
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.medicines), onBack) {
            NoemaMascot(
                type = BotAvatarType.PILL,
                messages = listOf(
                    if (scanning) stringResource(R.string.mq_medicine_1) else stringResource(R.string.mq_medicine_2),
                    stringResource(R.string.mq_medicine_3),
                ),
                state = if (scanning) BotAvatarState.WORKING else BotAvatarState.DEFAULT,
                size = 34.dp,
            )
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (manage) {
                Text(stringResource(R.string.scan_explain), color = Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton(stringResource(R.string.scan_prescription), photos.takePhoto, Modifier.weight(1f), icon = Icons.Filled.DocumentScanner,
                        enabled = !scanning)
                    SecondaryButton(stringResource(R.string.from_gallery), photos.pickPhoto, Modifier.weight(1f), icon = Icons.Filled.PhotoLibrary,
                        enabled = !scanning)
                }
                SecondaryButton(stringResource(R.string.add_medicine), { adding = true }, Modifier.fillMaxWidth())
            }
            if (scanning) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                CircularProgressIndicator(Modifier.padding(end = 12.dp))
                Text(stringResource(R.string.reading_prescription))
            }
            message?.let { m ->
                val text = when {
                    m.startsWith("!") -> m.drop(1)
                    m == "0" -> stringResource(R.string.scan_found_none)
                    else -> stringResource(R.string.scan_found, m.toInt())
                }
                Text(text, color = if (m.startsWith("!")) Danger else Ok, fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            notes.forEach { Text("• $it", color = Warn) }
            val list = meds
            if (list == null) CircularProgressIndicator()
            else if (list.isEmpty()) Text(stringResource(R.string.no_medicines), color = Muted)
            list?.forEach { m ->
                MedicineCard(m, manage,
                    onApprove = { scope.launch { runCatching { AppState.api!!.approveMedicine(ui.babyId, m.getString("id")) }
                        .onFailure { message = "!" + it.message }; reload() } },
                    onStop = { scope.launch { runCatching { AppState.api!!.stopMedicine(ui.babyId, m.getString("id")) }; reload() } },
                    onDelete = { scope.launch { runCatching { AppState.api!!.deleteMedicine(ui.babyId, m.getString("id")) }; reload() } },
                    onEdit = { editing = m })
            }
            Text(stringResource(R.string.dose_check_note), color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (adding || editing != null) MedicineEditor(editing, onDismiss = { adding = false; editing = null }) { body ->
        scope.launch {
            runCatching {
                val e = editing
                if (e == null) AppState.api!!.addMedicine(ui.babyId, body) else AppState.api!!.editMedicine(ui.babyId, e.getString("id"), body)
            }.onFailure { message = "!" + it.message }
            adding = false
            editing = null
            reload()
        }
    }
}

@Composable
private fun MedicineCard(m: JSONObject, manage: Boolean, onApprove: () -> Unit, onStop: () -> Unit, onDelete: () -> Unit, onEdit: () -> Unit) {
    val status = m.optString("status")
    val review = status == "pending_review"
    Card(colors = CardDefaults.cardColors(containerColor = Paper),
        border = if (review) androidx.compose.foundation.BorderStroke(2.dp, Warn) else null,
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.optString("name"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(when (status) {
                    "pending_review" -> stringResource(R.string.needs_review)
                    "approved" -> stringResource(R.string.active)
                    else -> stringResource(R.string.stopped)
                }, color = if (review) Warn else if (status == "approved") Ok else Muted, fontWeight = FontWeight.SemiBold)
            }
            listOfNotNull(m.str("ingredient"), m.str("strength"), m.str("form")).takeIf { it.isNotEmpty() }?.let {
                Text(it.joinToString(" · "), color = Muted)
            }
            Text(m.optString("dose_text"), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            m.str("ends_on")?.let { Text(stringResource(R.string.course_ends, it), color = Muted) }
            m.str("instructions")?.let { Text(it) }
            m.optJSONArray("unclear")?.let { a ->
                for (i in 0 until a.length()) {
                    val u = a.getJSONObject(i)
                    Text("⚠ " + stringResource(R.string.check_field, u.optString("field").replace('_', ' ')) +
                        (u.str("note")?.let { ": $it" } ?: ""), color = Warn, fontWeight = FontWeight.SemiBold)
                }
            }
            m.optJSONArray("check")?.let { a ->
                for (i in 0 until a.length()) {
                    val c = a.getJSONObject(i)
                    val (color, mark) = when (c.optString("level")) { "ok" -> Ok to "✓"; "check" -> Danger to "!"; else -> Muted to "i" }
                    Text("$mark ${c.optString("message")}", color = color)
                }
            }
            if (manage && status != "stopped") Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (review) BigButton(stringResource(R.string.approve), onApprove, Modifier.weight(1f))
                SecondaryButton(stringResource(R.string.edit), onEdit, Modifier.weight(1f))
                if (review) SecondaryButton(stringResource(R.string.delete), onDelete, Modifier.weight(1f))
                else SecondaryButton(stringResource(R.string.stop), onStop, Modifier.weight(1f))
            }
        }
    }
}

/** Add or edit a medicine. Times use Android's own accessible time picker. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MedicineEditor(initial: JSONObject?, onDismiss: () -> Unit, onSave: (JSONObject) -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf(initial?.str("name") ?: "") }
    var strength by remember { mutableStateOf(initial?.str("strength") ?: "") }
    var form by remember { mutableStateOf(initial?.str("form") ?: "syrup") }
    var instructions by remember { mutableStateOf(initial?.str("instructions") ?: "") }
    var asNeeded by remember { mutableStateOf(initial?.optBoolean("as_needed") ?: false) }
    val firstDose = initial?.optJSONArray("doses")?.optJSONObject(0)
    var amount by remember { mutableStateOf(
        (initial?.takeIf { it.optBoolean("as_needed") }?.optDouble("as_needed_amount") ?: firstDose?.optDouble("amount"))
            ?.takeIf { !it.isNaN() }?.let(::num) ?: "") }
    var unit by remember { mutableStateOf(initial?.str("as_needed_unit") ?: firstDose?.optString("unit") ?: "ml") }
    val times = remember { mutableStateListOf<String>().apply {
        initial?.optJSONArray("doses")?.let { a -> for (i in 0 until a.length()) add(a.getJSONObject(i).optString("time_of_day")) }
        if (isEmpty() && initial == null) add("09:00")
    } }
    var maxPerDay by remember { mutableStateOf(initial?.optInt("max_per_day", 0)?.takeIf { it > 0 }?.toString() ?: "") }
    var days by remember { mutableStateOf("") }
    val amountValue = amount.replace(',', '.').toDoubleOrNull()
    val valid = name.isNotBlank() && amountValue != null && amountValue > 0 && (asNeeded || times.isNotEmpty())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial == null) R.string.add_medicine else R.string.edit_medicine), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.medicine_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(strength, { strength = it }, label = { Text(stringResource(R.string.strength_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("syrup", "drops", "tablet", "sachet").forEach { f ->
                        FilterChip(form == f, { form = f }, { Text(f) }, Modifier.heightIn(min = 48.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.only_when_needed), modifier = Modifier.weight(1f))
                    Switch(asNeeded, { asNeeded = it })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(amount, { amount = it }, label = { Text(stringResource(R.string.amount_per_dose)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ml", "drops", "mg", "tablet").forEach { u -> FilterChip(unit == u, { unit = u }, { Text(u) }, Modifier.heightIn(min = 48.dp)) }
                }
                if (asNeeded) {
                    OutlinedTextField(maxPerDay, { maxPerDay = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.max_per_day)) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                } else {
                    Text(stringResource(R.string.dose_times))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        times.sorted().forEach { t ->
                            InputChip(true, { times.remove(t) }, { Text("$t  ✕") }, Modifier.heightIn(min = 48.dp)
                                .semantics { contentDescription = context.getString(R.string.remove_time, t) })
                        }
                        SecondaryButton(stringResource(R.string.add_time), {
                            TimePickerDialog(context, { _, h, m -> String.format(Locale.US, "%02d:%02d", h, m).let { if (it !in times) times += it } },
                                9, 0, android.text.format.DateFormat.is24HourFormat(context)).show()
                        })
                    }
                    OutlinedTextField(days, { days = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.course_days)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(instructions, { instructions = it }, label = { Text(stringResource(R.string.instructions)) }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            BigButton(stringResource(R.string.save), {
                val body = JSONObject().put("name", name.trim()).put("form", form).put("as_needed", asNeeded)
                    .put("strength", strength.trim().ifBlank { JSONObject.NULL })
                    .put("instructions", instructions.trim().ifBlank { JSONObject.NULL })
                if (asNeeded) {
                    body.put("as_needed_amount", amountValue).put("as_needed_unit", unit)
                    maxPerDay.toIntOrNull()?.let { body.put("max_per_day", it) }
                } else {
                    body.put("doses", JSONArray(times.sorted().map { JSONObject().put("time_of_day", it).put("amount", amountValue).put("unit", unit) }))
                    days.toIntOrNull()?.takeIf { it > 0 }?.let { body.put("course_days", it) }
                }
                onSave(body)
            }, enabled = valid)
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Shown on the medicine tile: today's doses to give, or a medicine by name. */
@Composable
internal fun MedicineTileDialog(onDismiss: () -> Unit, onLog: (JSONObject, String) -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<JSONObject?>(null) }
    var other by remember { mutableStateOf("") }
    val pending = ui.doses.filter { it.optString("kind") == "as_needed" || it.optString("status") in setOf("due", "missed", "upcoming") }
    ChoiceDialog(stringResource(R.string.tile_medicine), onDismiss) {
        pending.forEach { d ->
            val label = d.optString("name") + if (d.optString("kind") == "scheduled") " · " + localTime(d.optString("due")) else ""
            BigChoice(label) { open = d }
        }
        OutlinedTextField(other, { other = it }, label = { Text(stringResource(R.string.medicine_name)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        if (other.isNotBlank()) BigButton(stringResource(R.string.given), {
            onLog(JSONObject().put("kind", "medicine").put("medicine_name", other).put("status", "given"), other)
        }, Modifier.fillMaxWidth())
    }
    open?.let { DoseDialog(it) { open = null; onDismiss() } }
}

@Composable
internal fun PhotoButtons(onJpeg: (ByteArray) -> Unit) {
    val photos = rememberPhotoSource(1280, onJpeg)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton(stringResource(R.string.take_photo), photos.takePhoto, Modifier.weight(1f), icon = Icons.Filled.CameraAlt)
        SecondaryButton(stringResource(R.string.from_gallery), photos.pickPhoto, Modifier.weight(1f), icon = Icons.Filled.PhotoLibrary)
    }
}
