package app.noema.family.ui.screens

import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.BabyChangingStation
import androidx.compose.material.icons.filled.Bathtub
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Emergency
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Sick
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.LocalDrink
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.SportsHandball
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noema.family.R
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
import app.noema.family.ui.botavatars.BotAvatarType
import app.noema.family.ui.botavatars.NoemaMascot
import app.noema.family.ui.components.AlertCard
import app.noema.family.ui.components.BigButton
import app.noema.family.ui.components.SecondaryButton
import app.noema.family.ui.components.SectionTitle
import app.noema.family.ui.components.localTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

// ------------------------------------------------------------------ caregiver home

/**
 * The nanny / grandparent home. On a tablet (wide window): left = the baby now and the one thing to do next,
 * right = big picture tiles; SOS runs along the bottom. On a phone the same pieces stack.
 */
@Composable
fun CaregiverHome(ui: UiData, nav: app.noema.family.ui.Navigator) {
    LaunchedEffect(Unit) { while (true) { AppState.refreshCare(); AppState.refreshHome(); delay(60_000) } }
    val voice = { nav.go(app.noema.family.ui.Screen.VoiceNotes) }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        // Tablet in landscape: the home's baby control panel. Watch and act on the left, care on the right.
        if (maxWidth >= 720.dp) Row(Modifier.fillMaxSize().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.weight(1.05f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (ui.can("view_live")) LiveHeroCard(ui, nav)
                StateAndHeadline(ui.home)
                if (ui.can("send_commands") || ui.can("view_live")) QuickActions(ui, nav, liveDeviceOf(ui))
                AlertList(ui.openAlerts)
            }
            Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NextStepCard(ui)
                CareTiles(columns = 3, onVoiceNote = voice)
                DosesCard(ui)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SosButton() }
                    SecondaryButton(stringResource(R.string.emergency_card), { nav.go(app.noema.family.ui.Screen.EmergencyCard) },
                        Modifier.heightIn(min = 72.dp), icon = Icons.Filled.Emergency)
                }
            }
        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            NowPane(ui, nav)
            CareTiles(columns = 2, onVoiceNote = voice)
            RoutineChecklist(ui)
            SosButton()
            SecondaryButton(stringResource(R.string.emergency_card), { nav.go(app.noema.family.ui.Screen.EmergencyCard) },
                Modifier.fillMaxWidth(), icon = Icons.Filled.Emergency)
        }
    }
}

/** The baby right now, what needs doing, and the medicine card. */
@Composable
private fun NowPane(ui: UiData, nav: app.noema.family.ui.Navigator) {
    if (ui.can("view_live")) LiveHeroCard(ui, nav)
    StateAndHeadline(ui.home)
    if (ui.can("send_commands") || ui.can("view_live")) QuickActions(ui, nav, liveDeviceOf(ui))
    AlertList(ui.openAlerts)
    NextStepCard(ui)
    DosesCard(ui)
}

/** The routine step that is due now (or next), with one big Done button. */
@Composable
fun NextStepCard(ui: UiData) {
    val scope = rememberCoroutineScope()
    val step = ui.routineToday.firstOrNull { it.optString("status") in setOf("due", "missed") }
        ?: ui.routineToday.firstOrNull { it.optString("status") == "upcoming" } ?: return
    val due = step.optString("status") != "upcoming"
    val text = "${localTime(step.optString("due"))} · ${step.optString("title")}" +
        step.optString("details").takeIf { it.isNotBlank() && it != "null" }?.let { " · $it" }.orEmpty()
    Card(colors = CardDefaults.cardColors(containerColor = if (due) Orange else Paper), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(if (due) R.string.now_step else R.string.next_step), color = Ink, fontWeight = FontWeight.Bold)
            Text(text, color = Ink, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold)
            if (due) Button(
                onClick = { scope.launch { AppState.logCare(logFor(step)) } },
                modifier = Modifier.fillMaxWidth().height(64.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Ink, contentColor = Color.White),
            ) {
                Icon(Icons.Filled.CheckCircle, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.mark_done), fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** The care log a routine step produces when ticked off. */
private fun logFor(step: JSONObject): JSONObject {
    val note = "routine:${step.optString("id")}"
    val details = step.optString("details").takeIf { it.isNotBlank() && it != "null" }
    return when (step.optString("kind")) {
        "feed" -> JSONObject().put("kind", "feed").put("method", "bottle").apply {
            Regex("""(\d+)\s*ml""").find(details ?: "")?.groupValues?.get(1)?.toDoubleOrNull()?.let { put("amount_ml", it) }
        }
        "diaper" -> JSONObject().put("kind", "diaper").put("wet", true).put("dirty", false)
        "nap" -> JSONObject().put("kind", "sleep").put("phase", "start")
        "medicine" -> JSONObject().put("kind", "medicine").put("medicine_name", step.optString("title")).put("status", "given")
        "bath" -> JSONObject().put("kind", "activity").put("activity", "bath")
        "play" -> JSONObject().put("kind", "activity").put("activity", "play")
        else -> JSONObject().put("kind", "activity").put("activity", "other")
    }.put("note", note + (details?.let { " · $it" } ?: ""))
}

/** Picture tiles. Each speaks its name (if read-aloud is on) and opens a short choice. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CareTiles(columns: Int = 2, onVoiceNote: (() -> Unit)? = null) {
    var sheet by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var done by remember { mutableStateOf<String?>(null) }
    fun log(p: JSONObject, label: String) = scope.launch {
        runCatching { AppState.logCare(p) }.onSuccess {
            done = context.getString(R.string.logged, label)
            if (AppState.session.speakAlerts) Speaker.say(context.getString(R.string.logged, label))
        }
        sheet = null
    }
    val tiles = listOf(
        Triple("feed", R.string.tile_feed, Icons.Filled.LocalDrink),
        Triple("diaper", R.string.tile_diaper, Icons.Filled.BabyChangingStation),
        Triple("sleep", R.string.tile_sleep, Icons.Filled.Bedtime),
        Triple("medicine", R.string.tile_medicine, Icons.Filled.Medication),
        Triple("bath", R.string.tile_bath, Icons.Filled.Bathtub),
        Triple("play", R.string.tile_play, Icons.Filled.SportsHandball),
        Triple("temperature", R.string.tile_temperature, Icons.Filled.Thermostat),
        Triple("symptom", R.string.tile_symptom, Icons.Filled.Sick),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        maxItemsInEachRow = columns) {
        (if (onVoiceNote != null) tiles + Triple("voice", R.string.voice_notes, Icons.Filled.Mic) else tiles).forEach { (kind, label, icon) ->
            val text = stringResource(label)
            Tile(text, icon, Modifier.weight(1f)) {
                if (AppState.session.speakAlerts) Speaker.say(text)
                if (kind == "voice") onVoiceNote?.invoke()
                else if (kind == "bath") log(JSONObject().put("kind", "activity").put("activity", "bath"), text) else sheet = kind
            }
        }
    }
    done?.let { Text(it, color = Ok, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }

    when (sheet) {
        "feed" -> ChoiceDialog(stringResource(R.string.tile_feed), { sheet = null }) {
            Text(stringResource(R.string.bottle_ml))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(60, 90, 120, 150, 180, 210).forEach { ml ->
                    BigChoice("$ml ml") { log(JSONObject().put("kind", "feed").put("method", "bottle").put("amount_ml", ml), "$ml ml") }
                }
            }
            Text(stringResource(R.string.breastfeed))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("left" to R.string.left, "right" to R.string.right, "both" to R.string.both).forEach { (side, l) ->
                    val t = stringResource(l)
                    BigChoice(t) { log(JSONObject().put("kind", "feed").put("method", "breast").put("side", side), t) }
                }
            }
            var food by remember { mutableStateOf("") }
            OutlinedTextField(food, { food = it }, label = { Text(stringResource(R.string.solids_food)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            if (food.isNotBlank()) BigButton(stringResource(R.string.log_solids), {
                log(JSONObject().put("kind", "feed").put("method", "solids").put("food", food), food)
            }, Modifier.fillMaxWidth())
        }
        "diaper" -> DiaperDialog({ sheet = null }) { p, label -> log(p, label) }
        "sleep" -> ChoiceDialog(stringResource(R.string.tile_sleep), { sheet = null }) {
            BigChoice(stringResource(R.string.nap_started)) { log(JSONObject().put("kind", "sleep").put("phase", "start"), context.getString(R.string.nap_started)) }
            BigChoice(stringResource(R.string.nap_ended)) { log(JSONObject().put("kind", "sleep").put("phase", "end"), context.getString(R.string.nap_ended)) }
        }
        "medicine" -> MedicineTileDialog({ sheet = null }) { p, label -> log(p, label) }
        "temperature" -> TemperatureDialog({ sheet = null }) { p, label -> log(p, label) }
        "symptom" -> SymptomDialog({ sheet = null }) { p, label -> log(p, label) }
        "play" -> ChoiceDialog(stringResource(R.string.tile_play), { sheet = null }) {
            listOf("play" to R.string.play, "outdoor" to R.string.outdoor, "tummy_time" to R.string.tummy_time).forEach { (a, l) ->
                val t = stringResource(l)
                BigChoice(t) { log(JSONObject().put("kind", "activity").put("activity", a), t) }
            }
        }
    }
}

@Composable
private fun Tile(label: String, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.heightIn(min = 132.dp).clip(MaterialTheme.shapes.extraLarge).background(MaterialTheme.colorScheme.primaryContainer)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick).padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = OrangeText, modifier = Modifier.size(52.dp))
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun BigChoice(label: String, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.heightIn(min = 56.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Ink)) {
        Text(label, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun ChoiceDialog(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() } },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/** Wet / dirty plus a stool colour chart (pictures of colour with names, not colour alone). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiaperDialog(onDismiss: () -> Unit, onLog: (JSONObject, String) -> Unit) {
    var wet by remember { mutableStateOf(true) }
    var dirty by remember { mutableStateOf(false) }
    var color by remember { mutableStateOf<String?>(null) }
    val colors = listOf(
        "yellow" to (Color(0xFFE8C547) to R.string.stool_yellow), "green" to (Color(0xFF7A8F3A) to R.string.stool_green),
        "brown" to (Color(0xFF8B5A2B) to R.string.stool_brown), "black" to (Color(0xFF1C1C1C) to R.string.stool_black),
        "red" to (Color(0xFFB3261E) to R.string.stool_red), "white" to (Color(0xFFF2EFE6) to R.string.stool_white),
    )
    val label = stringResource(R.string.tile_diaper)
    ChoiceDialog(label, onDismiss) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(wet, { wet = !wet }, { Text(stringResource(R.string.wet)) }, Modifier.heightIn(min = 52.dp))
            FilterChip(dirty, { dirty = !dirty }, { Text(stringResource(R.string.dirty)) }, Modifier.heightIn(min = 52.dp))
        }
        if (dirty) {
            Text(stringResource(R.string.stool_colour))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                colors.forEach { (key, pair) ->
                    val (c, name) = pair
                    val selected = color == key
                    val n = stringResource(name)
                    Column(
                        Modifier.width(84.dp).clip(RoundedCornerShape(12.dp))
                            .border(if (selected) 3.dp else 1.dp, if (selected) Ink else Muted, RoundedCornerShape(12.dp))
                            .clickable(onClickLabel = n, role = Role.RadioButton) { color = key }.padding(6.dp)
                            .semantics(mergeDescendants = true) { contentDescription = n + if (selected) " ✓" else "" },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(c).border(1.dp, Muted, CircleShape))
                        Text(n, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                    }
                }
            }
            if (color in setOf("black", "red", "white")) Text(stringResource(R.string.stool_warning), color = Danger, fontWeight = FontWeight.Bold)
        }
        BigButton(stringResource(R.string.save), {
            onLog(JSONObject().put("kind", "diaper").put("wet", wet).put("dirty", dirty).apply { if (dirty) color?.let { put("stool_color", it) } }, label)
        }, Modifier.fillMaxWidth(), enabled = wet || dirty)
    }
}

@Composable
fun RoutineChecklist(ui: UiData) {
    if (ui.routineToday.isEmpty()) return
    SectionTitle(stringResource(R.string.todays_routine))
    ui.routineToday.forEach { r ->
        val status = r.optString("status")
        val (color, label) = when (status) {
            "done" -> Ok to stringResource(R.string.st_done, r.optString("done_by").takeIf { it.isNotBlank() && it != "null" }?.substringBefore(" (") ?: "")
            "due" -> OrangeText to stringResource(R.string.st_due)
            "missed" -> Danger to stringResource(R.string.st_missed)
            else -> Muted to stringResource(R.string.st_upcoming)
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            Text(localTime(r.optString("due")), fontWeight = FontWeight.Bold, modifier = Modifier.width(84.dp))
            Column(Modifier.weight(1f)) {
                Text(r.optString("title"), style = MaterialTheme.typography.bodyLarge)
                r.optString("details").takeIf { it.isNotBlank() && it != "null" }?.let { Text(it, color = Muted) }
            }
            Text(label, color = color, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** SOS: asks once to confirm, then alerts the whole family as an emergency. */
@Composable
fun SosButton() {
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    Button(
        onClick = { confirm = true },
        modifier = Modifier.fillMaxWidth().height(72.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Danger, contentColor = Color.White),
    ) { Text(stringResource(R.string.sos), fontSize = 22.sp, fontWeight = FontWeight.ExtraBold) }
    if (sent) Text(stringResource(R.string.sos_sent), color = Danger, fontWeight = FontWeight.Bold,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.sos_confirm), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.sos_explain))
                OutlinedTextField(note, { note = it }, label = { Text(stringResource(R.string.sos_note)) }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(onClick = {
                confirm = false
                scope.launch { sent = runCatching { AppState.api!!.sos(AppState.ui.value.babyId, note.ifBlank { null }) }.isSuccess }
            }, colors = ButtonDefaults.buttonColors(containerColor = Danger, contentColor = Color.White),
                modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.sos_send), fontWeight = FontWeight.Bold) }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

// ------------------------------------------------------------------ parents

/** Today at a glance for parents, with the same one-tap logging. */
@Composable
fun CareTodayCard(ui: UiData, onRoutine: () -> Unit, onInsights: () -> Unit) {
    val s = ui.careSummary ?: return
    var logging by remember { mutableStateOf(false) }
    Card(colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.care_today), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.care_line_feeds, s.optInt("feeds"), s.optInt("bottle_ml")) +
                (s.optString("last_feed").takeIf { it.isNotBlank() && it != "null" }?.let { " · " + stringResource(R.string.last_at, localTime(it)) } ?: ""))
            Text(stringResource(R.string.care_line_diapers, s.optInt("wet_diapers"), s.optInt("dirty_diapers")))
            Text(stringResource(R.string.care_line_sleep, s.optInt("sleep_minutes") / 60, s.optInt("sleep_minutes") % 60))
            if (s.optInt("routine_total") > 0) Text(stringResource(R.string.care_line_routine, s.optInt("routine_done"), s.optInt("routine_total")))
            if (s.optInt("doses_total") > 0) Text(stringResource(R.string.care_line_doses, s.optInt("doses_given"), s.optInt("doses_total")))
            s.optJSONObject("next_dose")?.let { d ->
                Text(stringResource(R.string.care_line_next_dose, d.optString("name"), d.optString("amount"), d.optString("time")),
                    color = if (d.optString("status") == "missed") Danger else Ink, fontWeight = FontWeight.SemiBold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(stringResource(R.string.log_care), { logging = !logging }, Modifier.weight(1f))
                SecondaryButton(stringResource(R.string.routine), onRoutine, Modifier.weight(1f))
            }
            if (ui.can("manage_members")) SecondaryButton(stringResource(R.string.caregiver_insights), onInsights, Modifier.fillMaxWidth())
            if (logging) CareTiles()
        }
    }
}

/** Parents set the day: time (Android's own accessible time picker), what, details. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoutineScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var items by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var time by remember { mutableStateOf("14:00") }
    var kind by remember { mutableStateOf("feed") }
    var title by remember { mutableStateOf("") }
    var details by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    suspend fun reload() { items = runCatching { AppState.api!!.routine(ui.babyId) }.getOrDefault(emptyList()) }
    LaunchedEffect(Unit) { reload() }
    val kinds = listOf("feed" to R.string.tile_feed, "diaper" to R.string.tile_diaper, "nap" to R.string.tile_sleep,
        "medicine" to R.string.tile_medicine, "bath" to R.string.tile_bath, "play" to R.string.tile_play)
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.routine), onBack) {
            NoemaMascot(
                type = BotAvatarType.HEXAGON,
                messages = listOf(stringResource(R.string.mq_care_1), stringResource(R.string.mq_care_2)),
                size = 34.dp,
            )
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.routine_help), style = MaterialTheme.typography.bodyLarge)
            items.forEach { r ->
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(r.optString("time_of_day"), fontWeight = FontWeight.Bold, modifier = Modifier.width(64.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.optString("title"), style = MaterialTheme.typography.bodyLarge)
                        r.optString("details").takeIf { it.isNotBlank() && it != "null" }?.let { Text(it, color = Muted) }
                    }
                    if (ui.can("manage_members")) SecondaryButton(stringResource(R.string.remove), {
                        scope.launch { runCatching { AppState.api!!.deleteRoutine(ui.babyId, r.optString("id")) }; reload(); AppState.refreshCare() }
                    })
                }
            }
            if (ui.can("manage_members")) {
                SectionTitle(stringResource(R.string.add_step))
                SecondaryButton(stringResource(R.string.at_time, time), {
                    val (h, mm) = time.split(":").map { it.toInt() }
                    TimePickerDialog(context, { _, hh, mi -> time = "%02d:%02d".format(hh, mi) }, h, mm, true).show()
                }, Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    kinds.forEach { (k, l) -> FilterChip(kind == k, { kind = k }, { Text(stringResource(l)) }, Modifier.heightIn(min = 48.dp)) }
                }
                OutlinedTextField(title, { title = it }, label = { Text(stringResource(R.string.step_title)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(details, { details = it }, label = { Text(stringResource(R.string.step_details)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                BigButton(stringResource(R.string.add_step), {
                    scope.launch {
                        val defaultTitle = context.getString(kinds.first { it.first == kind }.second)
                        error = runCatching {
                            AppState.api!!.addRoutine(ui.babyId, JSONObject().put("time_of_day", time).put("kind", kind)
                                .put("title", title.ifBlank { defaultTitle }).apply { if (details.isNotBlank()) put("details", details) })
                        }.exceptionOrNull()?.message
                        title = ""; details = ""
                        reload(); AppState.refreshCare()
                    }
                }, Modifier.fillMaxWidth())
                error?.let { Text(it, color = Danger) }
            }
        }
    }
}

/** For parents: who responds how fast, what gets logged, and crying with no one there. */
@Composable
fun CareInsightsScreen(onBack: () -> Unit) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    var data by remember { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(Unit) { data = runCatching { AppState.api!!.caregiverInsights(ui.babyId) }.getOrNull() }
    Column(Modifier.fillMaxSize()) {
        BackBar(stringResource(R.string.caregiver_insights), onBack) {
            NoemaMascot(
                type = BotAvatarType.BLOB,
                messages = listOf(stringResource(R.string.mq_care_3), stringResource(R.string.mq_care_4)),
                size = 34.dp,
            )
        }
        val d = data ?: return@Column
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.unattended_crying, d.optDouble("unattended_crying_min").toInt(), d.optInt("days")),
                style = MaterialTheme.typography.titleMedium)
            val people = d.optJSONArray("people") ?: return@Column
            for (i in 0 until people.length()) {
                val p = people.getJSONObject(i)
                val logs = p.optJSONObject("logs") ?: JSONObject()
                val logText = logs.keys().asSequence().joinToString { "$it ${logs.optInt(it)}" }.ifBlank { "–" }
                Card(colors = CardDefaults.cardColors(containerColor = Paper), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp).semantics(mergeDescendants = true) {}) {
                        Text("${p.optString("name")} · ${p.optString("role")}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.answered_alerts, p.optInt("alerts_answered")) +
                            (if (p.isNull("median_response_min")) "" else " · " + stringResource(R.string.median_response, p.optDouble("median_response_min").toString())))
                        Text(stringResource(R.string.logged_items, logText), color = Muted)
                    }
                }
            }
        }
    }
}
