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
    val error: String? = null,
) {
    val loggedIn get() = me != null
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
    var api: Api? = null
        private set
    private var socket: LiveSocket? = null

    fun init(context: Context) {
        if (::session.isInitialized) return
        session = Session(context.applicationContext)
        val token = session.token ?: return
        api = Api(session.server, token)
        scope.launch {
            runCatching {
                val me = api!!.me()
                _ui.update { it.copy(me = me) }
                loadBabies(session.babyId)
            }.onFailure { e ->
                if (e is ApiException && e.status == 401) logout() else _ui.update { it.copy(error = e.message) }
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
        _ui.update { it.copy(me = me, error = null) }
        loadBabies(null)
    }

    fun logout() {
        socket?.close()
        socket = null
        session.token = null
        session.babyId = null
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
        _ui.update { it.copy(baby = b, alerts = emptyList(), timeline = emptyList(), readings = emptyMap(), devices = emptyList()) }
        socket?.close()
        socket = LiveSocket(session.server, session.token!!, b.getString("id"), ::onMessage) { up ->
            scope.launch {
                _ui.update { it.copy(liveConnected = up) }
                if (up) refresh()
            }
        }.also { it.connect() }
        scope.launch { refresh() }
    }

    suspend fun refresh() {
        val a = api ?: return
        val ui = _ui.value
        if (ui.baby == null) return
        val id = ui.babyId
        try {
            val alerts = if (ui.can("view_alerts")) a.alerts(id) else emptyList()
            val timeline = if (ui.can("view_timeline")) a.timeline(id) else emptyList()
            val devices = if (ui.can("view_live")) a.devices(id) else emptyList()
            val readings = if (ui.can("view_readings")) a.readings(id).groupBy { it.optString("device_id") }
                .mapValues { (_, rs) -> rs.maxBy { r -> r.optString("ts") } } else emptyMap()
            val settings = runCatching { a.settings(id) }.getOrNull()
            val insights = if (ui.can("view_readings")) runCatching { a.insights(id) }.getOrNull() else null
            val routine = if (ui.can("view_care_logs")) runCatching { a.routineToday(id) }.getOrDefault(emptyList()) else emptyList()
            val summary = if (ui.can("view_care_logs")) runCatching { a.careSummary(id) }.getOrNull() else null
            _ui.update { it.copy(alerts = alerts, timeline = timeline, devices = devices, readings = readings,
                settings = settings, insights = insights, routineToday = routine, careSummary = summary, error = null) }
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
                val alert = JSONObject(p.toString()).put("ts", m.optString("ts"))
                _ui.update {
                    val item = JSONObject().put("type", "alert").put("id", alert.optString("alert_id"))
                        .put("ts", m.optString("ts")).put("kind", p.optString("category")).put("payload", alert)
                    it.copy(alerts = listOf(alert) + it.alerts.filter { a -> a.optString("alert_id") != alert.optString("alert_id") },
                        timeline = (listOf(item) + it.timeline).take(500))
                }
                _alerts.tryEmit(alert)
            }
            "alert_update" -> _ui.update {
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
        val id = ui.value.babyId
        val e = Envelopes.alertUpdate(id, alertId, action)
        runCatching { if (!sendLive(e)) api!!.sendEnvelope(id, e) }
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

    suspend fun refreshCare() {
        val a = api ?: return
        val id = ui.value.baby?.optString("id") ?: return
        if (!ui.value.can("view_care_logs")) return
        val routine = runCatching { a.routineToday(id) }.getOrNull() ?: return
        val summary = runCatching { a.careSummary(id) }.getOrNull()
        _ui.update { it.copy(routineToday = routine, careSummary = summary ?: it.careSummary) }
    }

    suspend fun saveSettings(s: JSONObject) {
        val saved = api!!.putSettings(ui.value.babyId, s)
        _ui.update { it.copy(settings = saved) }
    }

    private const val TAG = "NoemaState"
}
