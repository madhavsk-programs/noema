package app.noema.family.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Air
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SentimentVeryDissatisfied
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Button
import androidx.compose.material3.LocalContentColor
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.noema.family.R
import app.noema.family.data.AppState
import app.noema.family.data.UiData
import app.noema.family.ui.Cream
import app.noema.family.ui.Ink
import app.noema.family.ui.Muted
import app.noema.family.ui.Navigator
import app.noema.family.ui.Ok
import app.noema.family.ui.Orange
import app.noema.family.ui.Paper
import app.noema.family.ui.Screen
import app.noema.family.ui.components.AlertCard
import app.noema.family.ui.components.BigButton
import app.noema.family.ui.components.Dot
import app.noema.family.ui.components.SecondaryButton
import app.noema.family.ui.components.SectionTitle
import app.noema.family.ui.components.localTime
import kotlinx.coroutines.launch
import org.json.JSONObject

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreen(nav: Navigator) {
    val ui by AppState.ui.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val caregiver = ui.role == "caregiver"
    val homeList = androidx.compose.foundation.lazy.rememberLazyListState()
    val tabs = buildList {
        add(Triple(0, R.string.tab_home, Icons.Filled.Home))
        if (ui.can("view_care_logs")) add(Triple(3, R.string.tab_ai, Icons.Filled.AutoAwesome))
        if (!caregiver && ui.can("view_care_logs")) add(Triple(1, R.string.health, Icons.Filled.MedicalServices))
        if (!caregiver && ui.can("view_timeline")) add(Triple(2, R.string.tab_story, Icons.Filled.AutoStories))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    // On the tablet the nanny's screen is the home's baby control panel: say so under the name.
                    val hub = caregiver && androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 720
                    Column {
                        Text(ui.babyName, style = MaterialTheme.typography.headlineMedium)
                        if (hub) Text(stringResource(R.string.home_hub), style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    val connected = stringResource(if (ui.liveConnected) R.string.connected else R.string.reconnecting)
                    Row(Modifier.semantics(mergeDescendants = true) { contentDescription = connected },
                        verticalAlignment = Alignment.CenterVertically) {
                        Dot(if (ui.liveConnected) Ok else Orange)
                    }
                    // Stop every alarm on this phone until the person starts them again.
                    IconButton(onClick = { AppState.setAlertsPaused(!ui.alertsPaused) }, modifier = Modifier.size(56.dp)) {
                        Icon(if (ui.alertsPaused) Icons.Filled.NotificationsOff else Icons.Filled.NotificationsActive,
                            contentDescription = stringResource(if (ui.alertsPaused) R.string.start_alerts else R.string.stop_alerts),
                            tint = if (ui.alertsPaused) MaterialTheme.colorScheme.error else LocalContentColor.current)
                    }
                    IconButton(onClick = { nav.go(Screen.Settings) }, modifier = Modifier.size(56.dp)) {
                        Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Cream),
            )
        },
        bottomBar = {
            if (tabs.size > 1) androidx.compose.material3.ShortNavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                tabs.forEach { (i, label, icon) ->
                    androidx.compose.material3.ShortNavigationBarItem(selected = tab == i, onClick = { tab = i },
                        icon = { Icon(icon, null) }, label = { Text(stringResource(label)) })
                }
            }
        },
        containerColor = Cream,
    ) { pad ->
        val scope = rememberCoroutineScope()
        var refreshing by remember { mutableStateOf(false) }
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { scope.launch { refreshing = true; AppState.refresh(); refreshing = false } },
            modifier = Modifier.padding(pad).fillMaxSize(),
        ) {
            Column(Modifier.fillMaxSize()) {
                androidx.compose.animation.AnimatedVisibility(ui.alertsPaused) { AlertsStoppedBar() }
                androidx.compose.animation.AnimatedContent(if (tabs.any { it.first == tab }) tab else 0, label = "tab",
                    modifier = Modifier.weight(1f)) { t ->
                    when (t) {
                        0 -> if (caregiver) CaregiverHome(ui, nav) else ParentHome(ui, nav, homeList)
                        1 -> HealthScreen(nav, onBack = null)
                        3 -> AiTab(ui, nav)
                        else -> StoryTab(ui, nav)
                    }
                }
            }
        }
    }
}

/** Shown while alerts are stopped, so nobody forgets to start them again. */
@Composable
private fun AlertsStoppedBar() {
    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.padding(start = 18.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Filled.NotificationsOff, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Text(stringResource(R.string.alerts_stopped), style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
            Button(onClick = { AppState.setAlertsPaused(false) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.start))
            }
        }
    }
}

/** Story: NOEMA's account of the day, the moments worth keeping, and everything that happened, in one scrolling list. */
@Composable
private fun StoryTab(ui: UiData, nav: Navigator) {
    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize()) {
        if (ui.can("view_care_logs")) item { Box(Modifier.padding(horizontal = 16.dp)) { StoryCard() } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                (ui.devices.firstOrNull { it.optBoolean("online") } ?: ui.devices.firstOrNull())?.let { d ->
                    SecondaryButton(stringResource(R.string.rewind), {
                        nav.go(Screen.Rewind(d.optString("id"), d.optString("room").ifBlank { ui.babyName }))
                    }, Modifier.weight(1f), icon = Icons.Filled.History)
                }
                SecondaryButton(stringResource(R.string.memories), { nav.go(Screen.Memories) }, Modifier.weight(1f),
                    icon = Icons.Filled.PhotoLibrary)
            }
        }
        timelineItems(ui)
    }
}
