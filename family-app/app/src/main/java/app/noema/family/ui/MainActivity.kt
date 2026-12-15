package app.noema.family.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.push.Push
import app.noema.family.push.Speaker
import app.noema.family.ui.screens.ClipScreen
import app.noema.family.ui.screens.HomeScreen
import app.noema.family.ui.screens.LiveScreen
import app.noema.family.ui.screens.LoginScreen
import app.noema.family.ui.screens.MemoriesScreen
import app.noema.family.ui.screens.ZonesScreen
import app.noema.family.ui.screens.PairScreen
import app.noema.family.ui.screens.RewindScreen
import app.noema.family.ui.screens.SettingsScreen
import kotlinx.coroutines.delay
import org.json.JSONObject

/** Where the user is. A small back stack instead of a navigation library. */
sealed interface Screen {
    data object Home : Screen
    data class Live(val deviceId: String, val title: String) : Screen
    data class Rewind(val deviceId: String, val title: String) : Screen
    data class Clip(val clipId: String) : Screen
    data class Zones(val deviceId: String, val title: String) : Screen
    data object Memories : Screen
    data object Routine : Screen
    data object CareInsights : Screen
    data object Pair : Screen
    data object Health : Screen
    data object Medicines : Screen
    data object Vaccines : Screen
    data object Growth : Screen
    data object Milestones : Screen
    data object EmergencyCard : Screen
    data object VoiceNotes : Screen
    data object CryPatterns : Screen
    data object DoctorReport : Screen
    data object ParentVoice : Screen
    data object Settings : Screen
}

class Navigator {
    val stack = mutableStateListOf<Screen>(Screen.Home)
    val current: Screen get() = stack.last()
    fun go(s: Screen) { stack += s }
    fun back(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false
}

class MainActivity : ComponentActivity() {
    /** The language picked inside NOEMA wins over the phone's language (works on every Android version). */
    override fun attachBaseContext(base: android.content.Context) {
        val chosen = app.noema.family.data.Session(base).appLanguage
        if (chosen == null) return super.attachBaseContext(base)
        val config = android.content.res.Configuration(base.resources.configuration)
        config.setLocale(java.util.Locale.forLanguageTag(chosen))
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Phones stay upright; tablets (the nanny's) may turn for the two-pane layout.
        if (resources.configuration.smallestScreenWidthDp < 600)
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val lang = resources.configuration.locales[0].language.let { if (it in setOf("hi", "ta")) it else "en" }
        AppState.languageChanged(lang)
        Speaker.init(this)
        Speaker.setLanguage(lang)
        app.noema.family.push.AudioOut.init(this)
        setContent { App() }
    }
}

@Composable
private fun App() {
    val session = AppState.session
    var largeText by remember { mutableStateOf(session.largeText) }
    NoemaTheme(largeText = largeText) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val ui by AppState.ui.collectAsStateWithLifecycle()
            val relaunch by AppState.relaunch.collectAsStateWithLifecycle()
            val activity = LocalContext.current as? android.app.Activity
            LaunchedEffect(relaunch) { if (relaunch != null && relaunch != AppState.lang) activity?.recreate() }
            val nav = remember { Navigator() }
            val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
            LaunchedEffect(ui.loggedIn) {
                if (ui.loggedIn && Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            BackHandler(enabled = nav.stack.size > 1) { nav.back() }
            // After signing out (and in again) start from the home screen, not the last screen open.
            LaunchedEffect(ui.loggedIn) { if (!ui.loggedIn) while (nav.back()) Unit }

            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                if (!ui.loggedIn) LoginScreen()
                else when (val s = nav.current) {
                    Screen.Home -> HomeScreen(nav)
                    is Screen.Live -> LiveScreen(s.deviceId, s.title) { nav.back() }
                    is Screen.Rewind -> RewindScreen(s.deviceId, s.title) { nav.back() }
                    is Screen.Clip -> ClipScreen(s.clipId) { nav.back() }
                    is Screen.Zones -> ZonesScreen(s.deviceId, s.title) { nav.back() }
                    Screen.Memories -> MemoriesScreen { nav.back() }
                    Screen.Routine -> app.noema.family.ui.screens.RoutineScreen { nav.back() }
                    Screen.CareInsights -> app.noema.family.ui.screens.CareInsightsScreen { nav.back() }
                    Screen.Pair -> PairScreen { nav.back() }
                    Screen.Health -> app.noema.family.ui.screens.HealthScreen(nav) { nav.back() }
                    Screen.Medicines -> app.noema.family.ui.screens.MedicinesScreen { nav.back() }
                    Screen.Vaccines -> app.noema.family.ui.screens.VaccinesScreen { nav.back() }
                    Screen.Growth -> app.noema.family.ui.screens.GrowthScreen { nav.back() }
                    Screen.Milestones -> app.noema.family.ui.screens.MilestonesScreen { nav.back() }
                    Screen.EmergencyCard -> app.noema.family.ui.screens.EmergencyCardScreen { nav.back() }
                    Screen.VoiceNotes -> app.noema.family.ui.screens.VoiceNotesScreen { nav.back() }
                    Screen.CryPatterns -> app.noema.family.ui.screens.CryPatternsScreen { nav.back() }
                    Screen.DoctorReport -> app.noema.family.ui.screens.DoctorReportScreen(nav) { nav.back() }
                    Screen.ParentVoice -> app.noema.family.ui.screens.ParentVoiceScreen { nav.back() }
                    Screen.Settings -> SettingsScreen(onBack = { nav.back() }, onLargeText = { largeText = it })
                }
                if (ui.loggedIn) AlertBanner()
            }
        }
    }
}

/** New alerts slide in at the top, are announced by TalkBack, and can be read aloud. */
@Composable
private fun AlertBanner() {
    val context = LocalContext.current
    var alert by remember { mutableStateOf<JSONObject?>(null) }
    val ui by AppState.ui.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        AppState.incomingAlerts.collect { a ->
            if (a.optString("severity") == "info") return@collect
            alert = a
            if (AppState.session.alertsPaused) return@collect  // shown in the app, but silently
            if (app.noema.family.push.Ring.isFullScreen(a.optString("severity"))) {
                alert = null  // the full-screen alarm takes over
                app.noema.family.push.Ring.show(context, a.optString("alert_id"), a.optString("title"), a.optString("message"))
                return@collect
            }
            Push.show(context, a.optString("alert_id"), a.optString("title"), a.optString("message"), a.optString("severity"))
            if (AppState.session.speakAlerts) Speaker.say("${a.optString("title")}. ${a.optString("message")}")
        }
    }
    LaunchedEffect(alert) {
        if (alert != null) {
            delay(30_000)
            alert = null
        }
    }
    AnimatedVisibility(visible = alert != null, modifier = Modifier.fillMaxWidth()) {
        val a = alert ?: return@AnimatedVisibility
        val color = severityColor(a.optString("severity"))
        Card(
            colors = CardDefaults.cardColors(containerColor = Paper),
            border = androidx.compose.foundation.BorderStroke(3.dp, color),
            modifier = Modifier.fillMaxWidth().padding(12.dp).semantics { liveRegion = LiveRegionMode.Assertive },
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.NotificationsActive, contentDescription = null, tint = color)
                    Spacer(Modifier.width(8.dp))
                    Text(a.optString("title"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                Text(a.optString("message"), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 4.dp))
                Row {
                    if (ui.can("ack_alerts")) TextButton(onClick = {
                        AppState.acknowledge(a.optString("alert_id"))
                        alert = null
                    }) { Text(stringResource(R.string.im_with_baby), fontWeight = FontWeight.Bold) }
                    TextButton(onClick = { alert = null }) { Text(stringResource(R.string.close)) }
                }
            }
        }
    }
}
