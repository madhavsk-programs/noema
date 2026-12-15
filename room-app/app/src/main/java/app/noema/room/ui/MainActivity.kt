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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
        // Full-screen camera: hide the status and navigation bars (swipe from an edge shows them briefly).
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent {
            EyeTheme {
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
                        else -> WithPermissions {
                            // Monitoring starts as soon as the camera screen opens (it was the old screen's job).
                            LaunchedEffect(Unit) { MonitorService.start(this@MainActivity) }
                            EyeScreen(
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

    Row(Modifier.fillMaxSize().padding(24.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Center) {
        Text("NOEMA", color = Orange, fontSize = 44.sp, fontWeight = FontWeight.Black)
        Text("Turn this phone into the room's eye", color = Cream, fontSize = 20.sp)
        Spacer(Modifier.height(20.dp))
        error?.let { Text(it, color = Color(0xFFFF8A80)) }
    }
    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (scanning) {
            Text("Point at the QR code in the parent app", color = Cream)
            QrScanner(Modifier.fillMaxWidth().height(260.dp).clip(MaterialTheme.shapes.large)) { raw ->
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
    }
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

private fun statusLine(s: MonitorState): String = when {
    !s.running -> "Not monitoring"
    s.cameraBlocked -> "Camera is blocked"
    s.crying -> "Crying"
    s.babyVisible -> "Watching the baby"
    else -> "Watching the room"
}
