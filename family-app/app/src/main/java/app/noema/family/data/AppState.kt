package app.noema.family.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Everything the app shows. */
data class UiData(
    /** A saved session exists: stay signed in even while the profile can't load (server restarting, Wi-Fi drop). */
    val signedIn: Boolean = false,
    val me: JSONObject? = null,
    val babies: List<JSONObject> = emptyList(),
    val baby: JSONObject? = null,
    val devices: List<JSONObject> = emptyList(),
    val alerts: List<JSONObject> = emptyList(),
    val timeline: List<JSONObject> = emptyList(),
    /** Latest one-minute reading per room phone (device_id -> reading). */
    val readings: Map<String, JSONObject> = emptyMap(),
    val crying: Boolean = false,
    val liveConnected: Boolean = false,
    val settings: JSONObject? = null,
    val insights: JSONObject? = null,
    val routineToday: List<JSONObject> = emptyList(),
    val careSummary: JSONObject? = null,
    /** Today's medicine doses (scheduled and as-needed). */
    val doses: List<JSONObject> = emptyList(),
    /** The home screen summary: state, headline, rings, next-up chips, latest snapshot. */
    val home: JSONObject? = null,
    /** Which optional services the backend has: natural_voice, translation, reasoner. */
    val voice: JSONObject? = null,
    /** Alerts are stopped for this person (server pushes and this phone's sounds) until they start them again. */
    val alertsPaused: Boolean = false,
    val error: String? = null,
) {
    val loggedIn get() = signedIn || me != null
    val babyId: String get() = baby!!.getString("id")
    val babyName: String get() = baby?.optString("name") ?: "Baby"
    val role: String get() = baby?.optString("my_role") ?: ""
    fun can(permission: String): Boolean {
        val p = baby?.optJSONArray("my_permissions") ?: return false
        return (0 until p.length()).any { p.getString(it) == permission }
    }
    val openAlerts get() = alerts.filter { it.optString("status") in setOf("open", "escalated") }

    /** The room the baby was last seen in (the room phone that sees the baby most). */
    val babyRoom: String?
        get() = readings.entries.filter { it.value.optDouble("baby_in_view", 0.0) >= 0.3 }
            .maxByOrNull { it.value.optString("ts") }
            ?.let { (id, _) -> devices.firstOrNull { it.optString("id") == id }?.optString("room") }

    val latestReading: JSONObject? get() = readings.values.maxByOrNull { it.optString("ts") }
}

/**
 * App-wide state, kept up to date from REST + the live WebSocket. One per process.
 */
object AppState {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _ui = MutableStateFlow(UiData())
    val ui: StateFlow<UiData> = _ui.asStateFlow()

    private val _alerts = MutableSharedFlow<JSONObject>(extraBufferCapacity = 16)
    /** New alerts as they arrive (banners, spoken announcements). */
    val incomingAlerts: SharedFlow<JSONObject> = _alerts

    private val _signals = MutableSharedFlow<JSONObject>(extraBufferCapacity = 64)
    /** Live-video signals from room phones. */
    val signals: SharedFlow<JSONObject> = _signals

    private val _clips = MutableSharedFlow<JSONObject>(extraBufferCapacity = 32)
    /** Clips announced by the backend (Rewind minutes, event clips, snapshots). */
    val clips: SharedFlow<JSONObject> = _clips

    lateinit var session: Session
        private set

    private val _relaunch = MutableStateFlow<String?>(null)
    /** Set when the app must restart its screen in another language. */
    val relaunch: StateFlow<String?> = _relaunch

    /** The app's language (en, hi, ta), set by MainActivity from the resources in use. */
    @Volatile var lang: String = "en"
    var api: Api? = null
        private set
    private var socket: LiveSocket? = null

    fun init(context: Context) {
        if (::session.isInitialized) return
        session = Session(context.applicationContext)
        val token = session.token ?: return
        api = Api(session.server, token)
        _ui.update { it.copy(signedIn = true) }
        scope.launch {
            // Keep trying until the server answers; only a rejected token (401) signs out.
            var wait = 2_000L
            while (true) {
                val ok = runCatching {
                    val me = api!!.me()
                    _ui.update { it.copy(me = me, error = null) }
                    syncLanguage(me)
                    loadBabies(session.babyId)
                }.onFailure { e ->
                    if (e is ApiException && e.status == 401) logout() else _ui.update { it.copy(error = e.message) }
                }
                if (ok.isSuccess || api == null) break
                kotlinx.coroutines.delay(wait)
                wait = (wait * 2).coerceAtMost(15_000L)
            }
        }
    }

    suspend fun login(server: String, email: String, password: String) {
        val s = server.trim().trimEnd('/')
        val a = Api(s)
        val res = a.login(email.trim(), password)
        a.token = res.getString("token")
        api = a
        session.server = s
        session.token = a.token
        val me = a.me()
        // Load everything before switching to the home screen: setting `me` replaces the sign-in screen,
        // which cancels the coroutine this runs in (its scope belongs to that screen).
        // Switching language restarts the screen, which would cancel this sign-in half way: switch only at the end.
        val newLang = syncLanguage(me, restartNow = false)
        loadBabies(null)
        _ui.update { it.copy(signedIn = true, me = me, error = null) }
        newLang?.let { _relaunch.value = it }
    }

    /** Tell the backend which language this person reads, so pushes and answers arrive in it. */
    /** Returns the language the app must restart in (when not restarted right away), or null. */
    private suspend fun syncLanguage(me: JSONObject, restartNow: Boolean = true): String? {
        val a = api ?: return null
        // Only a language picked in NOEMA is sent: the phone's own language must not overwrite the person's choice
        // (the nanny's Hindi was replaced by an English emulator's locale).
        val chosen = session.appLanguage
        if (chosen != null && me.optString("language") != chosen) runCatching { a.patchMe(JSONObject().put("language", chosen)) }
        // A fresh device takes the person's own language (the nanny's tablet opens in Hindi).
        val theirs = me.optString("language")
        var restart: String? = null
        if (chosen == null && theirs in setOf("en", "hi", "ta") && theirs != lang) {
            session.appLanguage = theirs
            restart = theirs
        }
        val v = runCatching { a.voiceStatus() }.getOrNull()
        _ui.update { it.copy(voice = v) }
        if (restart != null && restartNow) { _relaunch.value = restart; return null }
        return restart
    }

    fun languageChanged(newLang: String) {
        lang = newLang
        val me = _ui.value.me ?: return
        scope.launch { syncLanguage(me) }
    }

    /** An alert's title and message in the reader's language (written by NOEMA-Reasoner). */
    private suspend fun localise(alert: JSONObject): JSONObject {
        if (lang == "en") return alert
        val a = api ?: return alert
        val babyId = _ui.value.baby?.optString("id") ?: return alert
        val t = runCatching { a.alertText(babyId, alert.optString("alert_id"), lang) }.getOrNull() ?: return alert
        return JSONObject(alert.toString()).put("title", t.optString("title")).put("message", t.optString("message"))
    }

    fun logout() {
        socket?.close()
        socket = null
        session.token = null
        session.babyId = null
        session.appLanguage = null  // the next person to sign in gets their own language
        api = null
        _ui.value = UiData()
    }

    private suspend fun loadBabies(preferred: String?) {
        val babies = api!!.babies()
        _ui.update { it.copy(babies = babies) }
        app.noema.family.push.Push.register()
        val pick = babies.firstOrNull { it.optString("id") == preferred } ?: babies.firstOrNull() ?: return
        selectBaby(pick)
    }

    fun selectBaby(b: JSONObject) {
        session.babyId = b.getString("id")
        // Caregivers often don't read the screen: read alerts and prompts aloud unless they turned it off.
        if (b.optString("my_role") == "caregiver" && !session.speakChosen) session.speakAlerts = true
        _ui.update { it.copy(baby = b, alerts = emptyList(), timeline = emptyList(), readings = emptyMap(), devices = emptyList(),
            alertsPaused = session.alertsPaused) }
        socket?.close()
        socket = LiveSocket(session.server, session.token!!, b.getString("id"), ::onMessage) { up ->
            scope.launch {
                _ui.update { it.copy(liveConnected = up) }
                if (up) refresh()
            }
        }.also { it.connect() }
        scope.launch { refresh() }
    }

    /** Stop or restart every alarm for this person: on this phone at once, and on the server so pushes stop too. */
    fun setAlertsPaused(paused: Boolean) {
        session.alertsPaused = paused
        _ui.update { it.copy(alertsPaused = paused) }
        if (paused) app.noema.family.push.NaturalVoice.stop()
        val a = api ?: return
        val id = _ui.value.baby?.optString("id") ?: return
        scope.launch { runCatching { a.setAlertsPaused(id, paused) }.onFailure { Log.w(TAG, "pause sync failed", it) } }
    }

    suspend fun refresh() {
        val a = api ?: return
        val ui = _ui.value
        if (ui.baby == null) return
        val id = ui.babyId
        try {
            val alerts = (if (ui.can("view_alerts")) a.alerts(id) else emptyList()).mapIndexed { i, al ->
                if (i < 15 && al.optString("severity") != "info") localise(al) else al
            }
            val timeline = if (ui.can("view_timeline")) a.timeline(id) else emptyList()
            val devices = if (ui.can("view_live")) a.devices(id) else emptyList()
            val readings = if (ui.can("view_readings")) a.readings(id).groupBy { it.optString("device_id") }
                .mapValues { (_, rs) -> rs.maxBy { r -> r.optString("ts") } } else emptyMap()
            val settings = runCatching { a.settings(id) }.getOrNull()
            val insights = if (ui.can("view_readings")) runCatching { a.insights(id) }.getOrNull() else null
            val routine = if (ui.can("view_care_logs")) runCatching { a.routineToday(id) }.getOrDefault(emptyList()) else emptyList()
            val summary = if (ui.can("view_care_logs")) runCatching { a.careSummary(id) }.getOrNull() else null
            val doses = if (ui.can("view_care_logs")) runCatching { a.dosesToday(id) }.getOrDefault(emptyList()) else emptyList()
            val home = if (ui.can("view_care_logs")) runCatching { a.home(id, lang) }.getOrNull() else null
            // The server's pause wins (set from another phone, or before a reinstall).
            runCatching { a.alertPrefs(id).optBoolean("paused") }.getOrNull()?.let { session.alertsPaused = it }
            _ui.update { it.copy(alerts = alerts, timeline = timeline, devices = devices, readings = readings,
                settings = settings, insights = insights, routineToday = routine, careSummary = summary, doses = doses, home = home ?: it.home,
                alertsPaused = session.alertsPaused, error = null) }
        } catch (e: Exception) {
            Log.w(TAG, "refresh failed", e)
            _ui.update { it.copy(error = e.message) }
        }
    }

    // ---------------------------------------------------------------- live messages

    private fun onMessage(m: JSONObject) = scope.launch {
        val type = m.optString("type")
        val p = m.optJSONObject("payload") ?: JSONObject()
        when (type) {
            "reading" -> _ui.update {
                val r = JSONObject(p.toString()).put("ts", p.optString("window_start")).put("device_id", m.optString("device_id"))
                p.optJSONObject("quality")?.let { q -> r.put("camera_blocked", q.optBoolean("camera_blocked")) }
                it.copy(readings = it.readings + (m.optString("device_id") to r))
            }
            "detection" -> _ui.update {
                val crying = if (p.optString("kind") == "cry") p.optString("phase") == "start" else it.crying
                val item = JSONObject().put("type", "detection").put("id", m.optString("id")).put("ts", m.optString("ts"))
                    .put("kind", p.optString("kind")).put("device_id", m.optString("device_id")).put("payload", p)
                it.copy(crying = crying, timeline = (listOf(item) + it.timeline).take(500))
            }
            "care_log" -> _ui.update {
                val item = JSONObject().put("type", "care_log").put("id", m.optString("id"))
                    .put("ts", p.optString("occurred_at")).put("kind", p.optString("kind")).put("payload", p)
                it.copy(timeline = (listOf(item) + it.timeline).take(500))
            }
            "heartbeat" -> _ui.update {
                it.copy(devices = it.devices.map { d ->
                    if (d.optString("id") == m.optString("device_id"))
                        JSONObject(d.toString()).put("last_heartbeat", p).put("online", true) else d
                })
            }
            "alert" -> {
                val alert = localise(JSONObject(p.toString()).put("ts", m.optString("ts")))
                _ui.update {
                    val item = JSONObject().put("type", "alert").put("id", alert.optString("alert_id"))
                        .put("ts", m.optString("ts")).put("kind", p.optString("category")).put("payload", alert)
                    it.copy(alerts = listOf(alert) + it.alerts.filter { a -> a.optString("alert_id") != alert.optString("alert_id") },
                        timeline = (listOf(item) + it.timeline).take(500))
                }
                _alerts.tryEmit(alert)
            }
            "alert_update" -> _ui.update {
                // Someone else is with the baby (or the alert is over): stop this phone's alarm too.
                if (p.optString("action") in setOf("with_baby", "dismissed", "resolved")) app.noema.family.push.Push.silence(p.optString("alert_id"))
                val status = mapOf("with_baby" to "acknowledged", "dismissed" to "resolved", "resolved" to "resolved",
                    "escalated" to "escalated")[p.optString("action")]
                if (status == null) it else it.copy(alerts = it.alerts.map { a ->
                    if (a.optString("alert_id") == p.optString("alert_id")) JSONObject(a.toString()).put("status", status) else a
                })
            }
            "clip" -> {
                _clips.tryEmit(JSONObject(p.toString()).put("device_id", m.optString("device_id")))
                if (p.optString("kind") == "snapshot") linkSnapshot(p)
            }
            "signal" -> _signals.tryEmit(m)
            // A doctor or parent changed a medicine: refresh today's doses at once.
            "notice" -> if (m.optString("kind") == "medicines_changed") refreshCare()
        }
    }

    /** Attach a newly uploaded snapshot to its timeline item. */
    private fun linkSnapshot(clip: JSONObject) = _ui.update {
        val eventId = clip.optString("event_id")
        if (eventId.isBlank()) it else it.copy(timeline = it.timeline.map { item ->
            if (item.optString("id") == eventId) JSONObject(item.toString()).apply {
                getJSONObject("payload").put("snapshot_id", clip.optString("clip_id"))
            } else item
        })
    }

    // ---------------------------------------------------------------- actions

    fun sendLive(envelope: JSONObject): Boolean = socket?.send(envelope) ?: false

    suspend fun sendCommand(payload: JSONObject, deviceId: String? = null) {
        val e = Envelopes.command(ui.value.babyId, payload, deviceId)
        if (!sendLive(e)) api!!.sendEnvelope(ui.value.babyId, e)
    }

    /** 👍 / 👎: teaches NOEMA which alerts matter to this family. */
    fun feedback(alertId: String, useful: Boolean) = acknowledge(alertId, if (useful) "feedback_useful" else "feedback_not_useful")

    fun acknowledge(alertId: String, action: String = "with_baby") = scope.launch {
        app.noema.family.push.Push.silence(alertId)  // stop the alarm first, before any network round trip
        // The alarm screen can open before the app has loaded the baby: fall back to the saved one.
        val id = ui.value.baby?.optString("id")?.ifBlank { null } ?: session.babyId ?: return@launch
        val e = Envelopes.alertUpdate(id, alertId, action)
        runCatching { if (!sendLive(e)) api!!.sendEnvelope(id, e) }.onFailure { Log.w(TAG, "acknowledge failed", it) }
        if (action == "with_baby") _ui.update {
            it.copy(alerts = it.alerts.map { a ->
                if (a.optString("alert_id") == alertId) JSONObject(a.toString()).put("status", "acknowledged") else a
            })
        }
    }

    /** Log care with one tap; refreshes today's checklist and summary. */
    suspend fun logCare(payload: JSONObject) {
        val id = ui.value.babyId
        val e = Envelopes.careLog(id, payload)
        if (!sendLive(e)) api!!.sendEnvelope(id, e)
        kotlinx.coroutines.delay(400)
        refreshCare()
    }

    /** Just the home summary (cheap): polled by the home screen and after live events. */
    suspend fun refreshHome() {
        val a = api ?: return
        val id = ui.value.baby?.optString("id") ?: return
        if (!ui.value.can("view_care_logs")) return
        runCatching { a.home(id, lang) }.getOrNull()?.let { h -> _ui.update { it.copy(home = h) } }
    }

    suspend fun refreshCare() {
        val a = api ?: return
        val id = ui.value.baby?.optString("id") ?: return
        if (!ui.value.can("view_care_logs")) return
        val routine = runCatching { a.routineToday(id) }.getOrNull() ?: return
        val summary = runCatching { a.careSummary(id) }.getOrNull()
        val doses = runCatching { a.dosesToday(id) }.getOrNull()
        _ui.update { it.copy(routineToday = routine, careSummary = summary ?: it.careSummary, doses = doses ?: it.doses) }
    }

    suspend fun saveSettings(s: JSONObject) {
        val saved = api!!.putSettings(ui.value.babyId, s)
        _ui.update { it.copy(settings = saved) }
    }

    private const val TAG = "NoemaState"
}
