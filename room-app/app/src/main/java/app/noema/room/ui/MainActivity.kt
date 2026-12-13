package app.noema.room.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.noema.room.MonitorService
import app.noema.room.MonitorState
import app.noema.room.Prefs
import app.noema.room.net.BackendClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Orange = Color(0xFFF28C28)
private val Cream = Color(0xFFFFF8EE)
private val Ink = Color(0xFF14110F)

class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Orange, background = Ink, surface = Ink)) {
                var paired by remember { mutableStateOf(prefs.isPaired) }
                var setupDone by remember { mutableStateOf(prefs.setupDone) }
                Box(Modifier.fillMaxSize().background(Ink)) {
                    when {
                        !paired -> PairScreen(prefs) { paired = true }
                        !setupDone -> WithPermissions {
                            SetupWizard {
                                prefs.setupDone = true
                                setupDone = true
                            }
                        }
                        else -> MonitorScreen(
                            onDim = ::setScreenBrightness,
                            onSetup = {
                                MonitorService.stop(this@MainActivity)
                                prefs.setupDone = false
                                setupDone = false
                            },
                            onUnpair = {
                                MonitorService.stop(this@MainActivity)
                                prefs.clear()
                                paired = false
                                setupDone = false
                            },
                        )
                    }
                }
            }
        }
    }

    private fun setScreenBrightness(level: Float?) {
        window.attributes = window.attributes.apply {
            screenBrightness = level ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }
}

private val REQUIRED = buildList {
    add(Manifest.permission.CAMERA)
    add(Manifest.permission.RECORD_AUDIO)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

@Composable
private fun PairScreen(prefs: Prefs, onPaired: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(prefs.serverUrl.ifBlank { "http://192.168.1.10:8000" }) }
    var code by remember { mutableStateOf("") }
    var room by remember { mutableStateOf("Nursery") }
    var scanning by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val camPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        scanning = ok
        if (!ok) error = "Camera permission is needed to scan the QR code."
    }

    fun pair(s: String, c: String) {
        busy = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { BackendClient.pair(s, c.trim().uppercase(), "Room phone (${Build.MODEL})", room) }
            }
            busy = false
            result.onSuccess { r ->
                prefs.serverUrl = s
                prefs.deviceToken = r.getString("device_token")
                prefs.deviceId = r.getString("device_id")
                prefs.babyId = r.getString("baby_id")
                onPaired()
            }.onFailure { error = it.message ?: "Could not reach NOEMA at $s" }
        }
    }

    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("NOEMA", color = Orange, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Text("Turn this phone into the room monitor", color = Cream, fontSize = 18.sp)
        if (scanning) {
            Text("Point at the QR code in the parent app", color = Cream)
            QrScanner(Modifier.fillMaxWidth().height(320.dp).clip(MaterialTheme.shapes.large)) { raw ->
                scanning = false
                val uri = Uri.parse(raw)
                val c = uri.getQueryParameter("code")
                val s = uri.getQueryParameter("server")
                if (c == null || s == null) error = "That isn't a NOEMA pairing code."
                else {
                    server = s
                    code = c
                    pair(s, c)
                }
            }
            OutlinedButton(onClick = { scanning = false }) { Text("Cancel") }
        } else {
            Button(
                onClick = {
                    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanning = true
                    else camPermission.launch(Manifest.permission.CAMERA)
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Ink),
            ) { Text("Scan QR code", fontSize = 18.sp) }
            Text("or enter the code", color = Cream.copy(alpha = 0.7f))
            OutlinedTextField(server, { server = it }, label = { Text("NOEMA server") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(code, { code = it }, label = { Text("Pairing code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(room, { room = it }, label = { Text("Room") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { pair(server.trim(), code) }, enabled = !busy && code.isNotBlank(),
                modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Pairing..." else "Pair") }
        }
        error?.let { Text(it, color = Color(0xFFFF8A80)) }
    }
}

/** Asks for camera, microphone and notification permission, then shows [content]. */
@Composable
private fun WithPermissions(content: @Composable () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun granted() = REQUIRED.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
    var ok by remember { mutableStateOf(granted()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { ok = granted() || it[Manifest.permission.CAMERA] == true && it[Manifest.permission.RECORD_AUDIO] == true }
    LaunchedEffect(Unit) { if (!ok) launcher.launch(REQUIRED) }
    if (ok) content() else Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text("NOEMA needs the camera and microphone to watch over the baby. They are analysed on this phone.", color = Cream, fontSize = 18.sp)
        Spacer(Modifier.height(16.dp))
        Button(onClick = { launcher.launch(REQUIRED) }, colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Ink)) {
            Text("Allow")
        }
    }
}

@Composable
private fun MonitorScreen(onDim: (Float?) -> Unit, onSetup: () -> Unit, onUnpair: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val state by MonitorService.state.collectAsState()
    var dim by remember { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.CAMERA] == true && res[Manifest.permission.RECORD_AUDIO] == true) MonitorService.start(ctx)
    }
    LaunchedEffect(Unit) {
        val missing = REQUIRED.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) MonitorService.start(ctx) else permissions.launch(missing.toTypedArray())
    }
    LaunchedEffect(dim, state.nightLight) {
        onDim(if (state.nightLight) state.nightLightBrightness.coerceIn(0.05f, 1f) else if (dim) 0.01f else null)
    }

    if (state.nightLight) {
        Box(Modifier.fillMaxSize().background(Color(0xFFFFB347)).clickable { dim = !dim })
        return
    }
    if (dim) {
        Box(Modifier.fillMaxSize().background(Color.Black).clickable { dim = false }, contentAlignment = Alignment.BottomCenter) {
            Text(statusLine(state), color = Color(0xFF3A3A3A), modifier = Modifier.padding(24.dp))
        }
        return
    }

    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp).clip(CircleShape).background(if (state.connected) Color(0xFF4CAF50) else Color(0xFFFFC107)))
            Spacer(Modifier.size(10.dp))
            Text(if (state.connected) "Connected" else "Connecting...", color = Cream)
        }
        Text("NOEMA", color = Orange, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text(statusLine(state), color = Cream, fontSize = 22.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Baby in view", state.babyVisible)
            Chip("Crying", state.crying)
            Chip("Live", state.liveViewers)
        }
        state.playing?.let { Text("Playing: ${it.replace('_', ' ')}", color = Orange) }
        Button(onClick = { dim = true }, modifier = Modifier.fillMaxWidth().height(52.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Ink)) {
            Text("Dim the screen (keeps monitoring)")
        }
        BodyLine(state)
        CaregiverPanel(state)
        PrivacyPanel(state)
        Text("Recent", color = Cream.copy(alpha = 0.7f))
        LazyColumn(Modifier.weight(1f)) {
            items(state.recent) { Text(it, color = Cream, fontSize = 14.sp, modifier = Modifier.padding(vertical = 3.dp)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { if (state.running) MonitorService.stop(ctx) else MonitorService.start(ctx) }) {
                Text(if (state.running) "Stop monitoring" else "Start monitoring")
            }
            OutlinedButton(onClick = onSetup) { Text("Setup") }
            OutlinedButton(onClick = onUnpair) { Text("Unpair") }
        }
    }
}

@Composable
private fun BodyLine(s: MonitorState) {
    val parts = buildList {
        add("Sleep: ${s.sleepState}")
        s.breathingRpm?.let { add("Breathing ~${it.toInt()}/min") }
        s.painScore?.let { add("Pain-like signs ${it.toInt()}/10") }
    }
    Text(parts.joinToString("  ·  "), color = Cream, fontSize = 15.sp)
}

/** Register the family's caregivers so NOEMA can tell when someone else is in the room. */
@Composable
private fun CaregiverPanel(s: MonitorState) {
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Color(0xFF221D1A)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Caregivers", color = Orange, fontWeight = FontWeight.Bold)
        if (s.caregivers.isEmpty()) Text("No one registered yet, so the unknown-person alert is off.", color = Cream, fontSize = 14.sp)
        s.caregivers.forEach { n ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(n, color = Cream, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { MonitorService.forget(n) }) { Text("Remove") }
            }
        }
        if (s.enrolling != null) {
            Text("${s.enrolling}: look at this phone for a few seconds…", color = Orange)
        } else {
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = {
                error = if (MonitorService.enroll(name)) null else "Start monitoring first, then try again."
                name = ""
            }, enabled = name.isNotBlank()) { Text("Register this person") }
            error?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 14.sp) }
        }
    }
}

/** What has left this phone: event data, and only the pictures/video the parents allowed. */
@Composable
private fun PrivacyPanel(s: MonitorState) {
    fun kb(b: Long) = if (b < 1024 * 1024) "${b / 1024} KB" else "${"%.1f".format(b / 1048576.0)} MB"
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(Color(0xFF221D1A)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Privacy", color = Orange, fontWeight = FontWeight.Bold)
        Text("Analysed on this phone: ${"%,d".format(s.framesAnalysed)} frames", color = Cream, fontSize = 14.sp)
        Text("Rewind kept on this phone: ${s.rewindMinutes.toInt()} min", color = Cream, fontSize = 14.sp)
        Text("Event data sent: ${kb(s.eventBytesSent)}${if (s.outboxWaiting > 0) " (${s.outboxWaiting} waiting)" else ""}", color = Cream, fontSize = 14.sp)
        Text("Snapshots sent: ${kb(s.imageBytesUploaded)} · Video sent on request: ${kb(s.videoBytesUploaded)}", color = Cream, fontSize = 14.sp)
        if (s.source == "file") Text("Analysing a recorded video (demo mode)", color = Orange, fontSize = 14.sp)
    }
}

@Composable
private fun Chip(label: String, on: Boolean) {
    Text(label, color = if (on) Ink else Cream.copy(alpha = 0.6f), fontSize = 13.sp,
        modifier = Modifier.clip(CircleShape).background(if (on) Orange else Color(0xFF2A2522)).padding(horizontal = 12.dp, vertical = 6.dp))
}

private fun statusLine(s: MonitorState): String = when {
    !s.running -> "Not monitoring"
    s.cameraBlocked -> "Camera is blocked"
    s.crying -> "Crying"
    s.babyVisible -> "Watching the baby"
    else -> "Watching the room"
}
