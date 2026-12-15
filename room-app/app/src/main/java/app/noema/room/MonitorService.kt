package app.noema.room

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.noema.room.audio.SoundPlayer
import app.noema.room.audio.SoundWatcher
import app.noema.room.live.LiveVideo
import app.noema.room.net.BackendClient
import app.noema.room.net.Envelopes
import app.noema.room.net.Outbox
import app.noema.room.rewind.MediaUploader
import app.noema.room.rewind.RewindRecorder
import app.noema.room.ui.MainActivity
import app.noema.room.vision.VisionPipeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit

/** What the room phone's screen shows. */
data class MonitorState(
    val running: Boolean = false,
    val connected: Boolean = false,
    val crying: Boolean = false,
    val babyVisible: Boolean = false,
    val cameraBlocked: Boolean = false,
    val liveViewers: Boolean = false,
    val playing: String? = null,
    val nightLight: Boolean = false,
    val nightLightBrightness: Float = 0.2f,
    val source: String = "camera",
    val rewindMinutes: Double = 0.0,
    val framesAnalysed: Long = 0,
    val eventBytesSent: Long = 0,
    val videoBytesUploaded: Long = 0,
    val imageBytesUploaded: Long = 0,
    val outboxWaiting: Long = 0,
    val sleepState: String = "unknown",
    val breathingRpm: Double? = null,
    val painScore: Double? = null,
    val caregivers: List<String> = emptyList(),
    val enrolling: String? = null,
    val recent: List<String> = emptyList(),
    /** Latest one-second sound window: how cry-like (0..1) and how loud. */
    val cryLevel: Float = 0f,
    val noiseDb: Double = 0.0,
    val zones: List<app.noema.room.vision.VisionPipeline.Zone> = emptyList(),
    val babyName: String = "Baby",
)

/**
 * The room phone's always-on service: camera + microphone analysis, one-minute readings,
 * detections, heartbeats, Rewind, commands from the family app, and live video.
 */
class MonitorService : LifecycleService(), SoundWatcher.Listener, VisionPipeline.Listener {

    private lateinit var prefs: Prefs
    private lateinit var env: Envelopes
    private lateinit var outbox: Outbox
    private lateinit var backend: BackendClient
    private lateinit var sound: SoundWatcher
    @Volatile private var noisyRoom = false
    private lateinit var vision: VisionPipeline
    private lateinit var live: LiveVideo
    private lateinit var recorder: RewindRecorder
    private lateinit var uploader: MediaUploader
    private val player = SoundPlayer()
    private val aggregator = ReadingAggregator()
    private var wakeLock: PowerManager.WakeLock? = null
    private var lightSensor: SensorEventListener? = null
    private var lastCharging: Boolean? = null
    private var batteryLowSent = false
    private var painMinutes = 0
    private var lastPainAt = 0L
    private var noisyMinutes = 0
    private var brightMinutes = 0
    private val lastCondition = HashMap<String, Long>()

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        startInForeground()
        if (!prefs.isPaired) {
            stopSelf()
            return
        }
        env = Envelopes(prefs.babyId, prefs.deviceId)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "noema:monitor").apply { acquire() }

        outbox = Outbox(this)
        backend = BackendClient(prefs.serverUrl, prefs.deviceToken, outbox, ::onBackendMessage) { up ->
            _state.update { it.copy(connected = up) }
            if (up) lifecycleScope.launch(Dispatchers.IO) { syncFromBackend() }
        }
        recorder = RewindRecorder(File(filesDir, "rewind"), prefs.rewindHours.toDouble()) { seg -> uploader.onSegmentClosed(seg) }
        uploader = MediaUploader(backend, recorder).apply {
            snapshotsEnabled = prefs.snapshots
            eventClipsEnabled = prefs.eventClips
        }
        live = LiveVideo(this, env, { backend.sendNow(it) }, ::iceServers) { active ->
            if (active) sound.pause() else sound.resume()
            _state.update { it.copy(liveViewers = active) }
        }
        sound = SoundWatcher(this, this).also { it.pcmTap = recorder::onAudio; it.noisyRoom = noisyRoom }
        vision = VisionPipeline(this, this, this).also {
            it.zones = VisionPipeline.Zone.parse(prefs.zones())
            it.aloneMinutes = prefs.aloneMinutes.toDouble()
            it.sinks += live
            it.sinks += recorder
        }

        backend.start()
        sound.start()
        vision.start()
        startLightSensor()
        instance = this
        _state.update { it.copy(running = true, caregivers = vision.known?.names ?: emptyList(), zones = vision.zones,
            babyName = prefs.babyName) }
        log("Monitoring started")

        lifecycleScope.launch(Dispatchers.Default) { minuteLoop() }
        lifecycleScope.launch(Dispatchers.Default) { heartbeatLoop() }
    }

    override fun onDestroy() {
        instance = null
        _state.update { MonitorState() }
        if (::vision.isInitialized) vision.stop()
        if (::sound.isInitialized) sound.stop()
        if (::recorder.isInitialized) recorder.stop()
        if (::uploader.isInitialized) uploader.stop()
        if (::live.isInitialized) live.release()
        player.stop()
        if (::backend.isInitialized) backend.stop()
        lightSensor?.let { getSystemService(SensorManager::class.java).unregisterListener(it) }
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    /** Zones and privacy settings may have changed while this phone was offline. */
    private fun syncFromBackend() {
        val me = backend.deviceMe() ?: return
        me.optString("baby_name").takeIf { it.isNotBlank() }?.let { n -> prefs.babyName = n; _state.update { it.copy(babyName = n) } }
        me.optJSONArray("zones")?.let { applyZones(it) }
        me.optJSONObject("settings")?.let { applySettings(it) }
    }

    // ------------------------------------------------------------ loops

    private suspend fun minuteLoop() {
        while (lifecycleScope.isActive) {
            val now = Instant.now()
            val nextMinute = now.truncatedTo(ChronoUnit.MINUTES).plus(1, ChronoUnit.MINUTES)
            delay(nextMinute.toEpochMilli() - now.toEpochMilli())
            val windowStart = nextMinute.minus(1, ChronoUnit.MINUTES)
            val pain = painScore()
            val reading = aggregator.takeReading(windowStart, vision.sleep.state, pain?.first)
            backend.send(env.envelope("reading", reading, ts = nextMinute))
            checkRoomConditions(reading)
            refreshCounters()
        }
    }

    /**
     * Pain-like signs for the last minute, FLACC-inspired: face (grimace), cry (strength and
     * continuity) and activity (restless movement), each 0..2, scaled to 0..10. Needs the baby
     * in view. Two minutes at 5+ -> a pain_signs detection with the breakdown and a photo.
     * Signs often seen with pain or discomfort, not a diagnosis.
     */
    private fun painScore(): Pair<Double, Map<String, Int>>? {
        val face = vision.takeFaceSign()
        if (!_state.value.babyVisible) { painMinutes = 0; return null }
        val (cry, intensity) = aggregator.cryNow()
        val move = aggregator.movementNow()
        val signs = mapOf(
            "face" to face,
            "cry" to when { cry >= 40 && intensity >= 0.6 -> 2; cry >= 10 -> 1; else -> 0 },
            "activity" to when { move >= 0.45 -> 2; move >= 0.2 -> 1; else -> 0 },
        )
        val score = signs.values.sum() / 6.0 * 10
        painMinutes = if (score >= 5) painMinutes + 1 else 0
        val now = System.currentTimeMillis()
        if (painMinutes >= 2 && now - lastPainAt > 15 * 60_000) {
            lastPainAt = now
            val e = env.detection("body", 0.7, mapOf("what" to "pain_signs", "pain_score" to Math.round(score * 10) / 10.0,
                "signs" to JSONObject(signs.mapValues { it.value.toDouble() })))
            uploader.snapshot(vision.lastBitmap, e.getString("id"))?.let { e.getJSONObject("payload").put("snapshot_id", it) }
            backend.send(e)
            log("Pain-like signs (${score.toInt()}/10)")
        }
        _state.update { it.copy(painScore = score) }
        return score to signs
    }

    /** Too noisy or too bright for 2+ minutes while the baby sleeps -> room_condition (max once per 30 min). */
    private fun checkRoomConditions(r: JSONObject) {
        val asleep = r.optString("sleep_state") == "asleep"
        val noise = r.optDouble("noise_db", Double.NaN)
        val light = r.optDouble("light_lux", Double.NaN)
        noisyMinutes = if (asleep && noise > NOISY_DB) noisyMinutes + 1 else 0
        brightMinutes = if (asleep && light > BRIGHT_LUX) brightMinutes + 1 else 0
        if (noisyMinutes >= 2) condition("too_noisy", noise, "dB")
        if (brightMinutes >= 2) condition("too_bright", light, "lux")
    }

    private fun condition(what: String, value: Double, unit: String) {
        val now = System.currentTimeMillis()
        if (now - (lastCondition[what] ?: 0L) < 30 * 60_000) return
        lastCondition[what] = now
        detect("room_condition", 0.8, "what" to what, "value" to Math.round(value * 10) / 10.0, "unit" to unit)
        log("Room ${what.replace('_', ' ')} (${value.toInt()} $unit)")
    }

    private suspend fun heartbeatLoop() {
        while (lifecycleScope.isActive) {
            sendHeartbeat()
            refreshCounters()
            delay(30_000)
        }
    }

    private fun refreshCounters() = _state.update {
        it.copy(
            rewindMinutes = recorder.minutesAvailable(),
            framesAnalysed = vision.framesAnalysed.get(),
            eventBytesSent = backend.bytesSent.get(),
            videoBytesUploaded = uploader.videoBytesUploaded.get(),
            imageBytesUploaded = uploader.imageBytesUploaded.get(),
            outboxWaiting = outbox.size(),
            source = vision.source,
            sleepState = vision.sleep.state,
            breathingRpm = vision.breathingRpm,
        )
    }

    private fun sendHeartbeat() {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0) level * 100.0 / scale else 0.0
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val tempC = (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val freeMb = StatFs(Environment.getDataDirectory().path).availableBytes / 1_048_576.0
        val s = _state.value

        val hb = JSONObject()
            .put("battery_pct", pct).put("charging", plugged).put("temperature_c", tempC)
            .put("storage_free_mb", freeMb).put("camera_ok", !s.cameraBlocked).put("mic_ok", true)
            .put("rewind_minutes", Math.round(recorder.minutesAvailable() * 10) / 10.0)
            .put("video_source", vision.source)
            .put("video_files", JSONArray(VisionPipeline.listVideos(this)))
            .put("frames_analysed", vision.framesAnalysed.get())
            .put("bytes_sent", backend.bytesSent.get())
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("model_versions", JSONObject().put("detector", "efficientdet_lite0").put("sound", "yamnet"))
        recorder.oldestStart()?.let { hb.put("rewind_from", Envelopes.iso(it)) }
        backend.send(env.envelope("heartbeat", hb))

        if (lastCharging != null && lastCharging != plugged) {
            detect("device_health", 0.99, "what" to if (plugged) "charging" else "unplugged", "battery_pct" to pct)
        }
        lastCharging = plugged
        if (pct < 20 && !plugged && !batteryLowSent) {
            batteryLowSent = true
            detect("device_health", 0.99, "what" to "battery_low", "battery_pct" to pct)
        } else if (pct > 30 || plugged) batteryLowSent = false
        if (tempC >= 45) detect("device_health", 0.9, "what" to "overheating", "temperature_c" to tempC)
        if (freeMb < 400) detect("device_health", 0.9, "what" to "storage_low", "storage_free_mb" to freeMb)
    }

    // ------------------------------------------------------------ detectors

    override fun onWindow(seconds: Double, isCry: Boolean, cryScore: Double, decibels: Double) {
        aggregator.addAudio(seconds, isCry, cryScore, decibels)
        if (isCry) vision.sleep.onCry(System.currentTimeMillis())
        _state.update { it.copy(cryLevel = cryScore.toFloat().coerceIn(0f, 1f), noiseDb = decibels) }
    }

    override fun onCryStart(score: Double, pitchHz: Double?) {
        _state.update { it.copy(crying = true) }
        detect("cry", score, "phase" to "start", "intensity" to score.coerceIn(0.0, 1.0), "pitch_hz" to pitchHz, snapshot = true)
        log("Crying started")
    }

    override fun onCryEnd(durationSeconds: Double, meanScore: Double, pitchHz: Double?) {
        _state.update { it.copy(crying = false) }
        detect("cry", meanScore.coerceAtLeast(0.5), "phase" to "end", "duration_s" to durationSeconds, "pitch_hz" to pitchHz)
        log("Crying stopped after ${durationSeconds.toInt()} s")
    }

    override fun onCough(score: Double) {
        aggregator.addCough()
        detect("cough", score, "count" to 1)
    }

    override fun onDangerousSound(label: String, score: Double, decibels: Double) {
        detect("dangerous_sound", score, "label" to label, "loudness_db" to decibels, snapshot = true, clip = true)
        log("Heard: ${label.replace('_', ' ')}")
    }

    override fun onFrame(motion: Double, babyVisible: Boolean, adultPresent: Boolean, blocked: Boolean,
                         inCot: Boolean?, quality: Double) {
        aggregator.addVideo(motion, babyVisible, adultPresent, blocked, inCot, quality)
        if (_state.value.babyVisible != babyVisible) _state.update { it.copy(babyVisible = babyVisible) }
    }

    override fun onCameraBlocked(blocked: Boolean) {
        _state.update { it.copy(cameraBlocked = blocked) }
        detect("device_health", 0.99, "what" to if (blocked) "camera_blocked" else "camera_ok")
        log(if (blocked) "Camera blocked" else "Camera clear again")
    }

    override fun onZone(zoneId: String, zoneName: String, zoneKind: String, entered: Boolean, confidence: Double) {
        detect("zone", confidence, "zone_id" to zoneId, "zone_name" to zoneName, "zone_kind" to zoneKind,
            "transition" to if (entered) "enter" else "exit", snapshot = entered, clip = entered && zoneKind == "danger")
        log("${if (entered) "Entered" else "Left"} $zoneName")
    }

    override fun onHazard(label: String, distance: Double, confidence: Double) {
        detect("hazard_object", confidence, "label" to label, "distance" to distance, snapshot = true, clip = true)
        log("Saw a $label near the baby")
    }

    override fun onPresence(what: String, confidence: Double, aloneSeconds: Double?) {
        val important = what in setOf("out_of_view", "out_of_cot", "baby_alone")
        detect("presence", confidence, "what" to what, "alone_seconds" to aloneSeconds,
            snapshot = important, clip = what == "baby_alone" || what == "out_of_cot")
        log(what.replace('_', ' ').replaceFirstChar { it.uppercase() })
    }

    override fun onBody(what: String, confidence: Double, breathingRpm: Double?) {
        if (what == "smile") {
            val e = env.detection("body", confidence, mapOf("what" to "smile"))
            uploader.memory(vision.lastBitmap, e.getString("id"))
            backend.send(e)
            log("Smile saved to Memories")
            return
        }
        detect("body", confidence, "what" to what, "breathing_rpm" to breathingRpm,
            snapshot = what == "face_covered" || what == "breathing_irregular", clip = what == "face_covered")
        log(what.replace('_', ' ').replaceFirstChar { it.uppercase() })
    }

    override fun onBreathing(rpm: Double, quality: Double) {
        aggregator.addBreathing(rpm)
        _state.update { it.copy(breathingRpm = rpm) }
    }

    override fun onUnknownAdult(bestMatch: Double) {
        detect("unknown_adult", 0.7, "best_match_score" to bestMatch.coerceIn(0.0, 1.0), snapshot = true, clip = true)
        log("Someone not registered is in the room")
    }

    override fun onEnrolled(name: String, samples: Int) {
        val done = samples >= 5
        _state.update { it.copy(enrolling = if (done) null else name, caregivers = vision.known?.names ?: emptyList()) }
        if (done) log("$name registered as a caregiver")
    }

    /** Sends a detection. Optionally attaches a snapshot and/or marks the minute for an event clip (if allowed). */
    private fun detect(kind: String, confidence: Double, vararg fields: Pair<String, Any?>,
                       snapshot: Boolean = false, clip: Boolean = false) {
        val e = env.detection(kind, confidence, fields.toMap())
        val id = e.getString("id")
        if (snapshot) uploader.snapshot(vision.lastBitmap, id)?.let { e.getJSONObject("payload").put("snapshot_id", it) }
        if (clip) uploader.eventClip(id)
        backend.send(e)
    }

    // ------------------------------------------------------------ commands from the family app

    private fun onBackendMessage(msg: JSONObject) {
        val payload = msg.optJSONObject("payload") ?: return
        when (msg.optString("type")) {
            "signal" -> live.onSignal(payload)
            "command" -> runCatching { onCommand(payload) }.onFailure { Log.w(TAG, "command failed", it) }
        }
    }

    /** Downloads the parent's voice (once per asset) and plays it; falls back to the lullaby if there is none. */
    private fun playParentVoice(which: String, volume: Double, duration: Double) = Thread {
        val cached = java.io.File(cacheDir, "parent_voice_$which.audio")
        val bytes = if (which != "latest" && cached.exists()) cached.readBytes()
        else BackendClient.fetchVoice(prefs.serverUrl, prefs.deviceToken, which)
        if (bytes == null) {
            player.play("lullaby", volume, duration)
            _state.update { it.copy(playing = "lullaby") }
            log("No parent voice yet: playing the lullaby")
            return@Thread
        }
        cached.writeBytes(bytes)
        player.playFile(cached.absolutePath, volume, duration)
        _state.update { it.copy(playing = "parent_voice") }
        log("Playing the parent's voice")
    }.start()

    private fun onCommand(p: JSONObject) {
        when (p.optString("action")) {
            "play_sound" -> {
                val sound = p.optString("sound", "white_noise")
                val duration = if (p.has("duration_s") && !p.isNull("duration_s")) p.getDouble("duration_s") else 15 * 60.0
                val volume = p.optDouble("volume", 0.6)
                if (sound == "parent_voice") {
                    playParentVoice(p.optString("asset_id").takeIf { it.isNotBlank() && it != "null" } ?: "latest", volume, duration)
                    return
                }
                player.play(sound, volume, duration)
                _state.update { it.copy(playing = sound) }
                log("Playing ${sound.replace('_', ' ')}")
            }
            "stop_sound" -> {
                player.stop()
                _state.update { it.copy(playing = null) }
                log("Sound stopped")
            }
            "night_light" -> {
                val on = p.optBoolean("on")
                _state.update { it.copy(nightLight = on, nightLightBrightness = p.optDouble("brightness", 0.2).toFloat()) }
                log("Night light ${if (on) "on" else "off"}")
            }
            "set_zones" -> p.optJSONArray("zones")?.let { applyZones(it) }
            "set_settings" -> p.optJSONObject("settings")?.let { applySettings(it) }
            "snapshot" -> {
                uploader.snapshot(vision.lastBitmap, null)
                log("Snapshot sent")
            }
            "rewind_request" -> {
                val from = Instant.parse(p.getString("start"))
                val to = Instant.parse(p.getString("end"))
                uploader.rewindRequest(p.getString("request_id"), from, to)
                log("Sending Rewind ${from.atZone(java.time.ZoneId.systemDefault()).toLocalTime().withNano(0)}")
            }
            "use_video_source" -> {
                if (p.optString("source") == "file") {
                    val name = p.optString("file_name")
                    if (vision.useFile(name)) log("Analysing video: $name") else log("Video not found: $name")
                } else {
                    vision.useCamera()
                    log("Back to the camera")
                }
                refreshCounters()
            }
            else -> Log.i(TAG, "command not handled: ${p.optString("action")}")
        }
    }

    private fun applyZones(zones: JSONArray) {
        prefs.zonesJson = zones.toString()
        vision.zones = VisionPipeline.Zone.parse(zones)
        _state.update { it.copy(zones = vision.zones) }
        log("Zones updated (${zones.length()})")
    }

    private fun applySettings(s: JSONObject) {
        prefs.snapshots = s.optBoolean("snapshots", true)
        prefs.eventClips = s.optBoolean("event_clips", false)
        prefs.rewindHours = s.optDouble("rewind_hours", 4.0).toFloat()
        prefs.aloneMinutes = s.optDouble("alone_minutes", 5.0).toFloat()
        vision.aloneMinutes = prefs.aloneMinutes.toDouble()
        noisyRoom = s.optBoolean("noisy_room", false)
        if (::sound.isInitialized) sound.noisyRoom = noisyRoom
        uploader.snapshotsEnabled = prefs.snapshots
        uploader.eventClipsEnabled = prefs.eventClips
        recorder.keepHours = prefs.rewindHours.toDouble()
        recorder.prune()
        log("Privacy settings updated")
    }

    // ------------------------------------------------------------ helpers

    private fun iceServers(): List<PeerConnection.IceServer> {
        val cfg = runCatching { BackendClient.rtcConfig(prefs.serverUrl, prefs.deviceToken) }.getOrNull()
        val list = cfg?.optJSONArray("ice_servers") ?: return listOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
        return (0 until list.length()).map { i ->
            val s = list.getJSONObject(i)
            val urls = s.getJSONArray("urls").let { a -> (0 until a.length()).map { a.getString(it) } }
            PeerConnection.IceServer.builder(urls).apply {
                if (s.has("username") && !s.isNull("username")) setUsername(s.getString("username"))
                if (s.has("credential") && !s.isNull("credential")) setPassword(s.getString("credential"))
            }.createIceServer()
        }
    }

    private fun startLightSensor() {
        val sm = getSystemService(SensorManager::class.java)
        val sensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
        lightSensor = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { aggregator.lightLux = e.values[0].toDouble() }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }.also { sm.registerListener(it, sensor, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    private fun startInForeground() {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, NoemaRoomApp.CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_noema)
            .setContentTitle("NOEMA is watching the room")
            .setContentText("Video and sound are analysed on this phone. Rewind stays on this phone.")
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    }

    private fun log(line: String) {
        val stamp = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
        _state.update { it.copy(recent = (listOf("$stamp  $line") + it.recent).take(30)) }
    }

    companion object {
        private const val TAG = "NoemaMonitor"
        private const val NOTIFICATION_ID = 1
        private const val NOISY_DB = 55.0
        private const val BRIGHT_LUX = 60.0
        private val _state = MutableStateFlow(MonitorState())
        val state: StateFlow<MonitorState> = _state
        @Volatile private var instance: MonitorService? = null

        /** Register a caregiver: they look at the room phone for a few seconds (monitoring must be on). */
        fun enroll(name: String): Boolean {
            val s = instance ?: return false
            if (s.vision.known == null || name.isBlank()) return false
            s.vision.startEnrolment(name)
            _state.update { it.copy(enrolling = name) }
            return true
        }

        fun forget(name: String) {
            val s = instance ?: return
            s.vision.known?.remove(name)
            _state.update { it.copy(caregivers = s.vision.known?.names ?: emptyList()) }
        }

        /** A command from the room phone's own screen (soothe, night light), handled like one from the family app. */
        /** Frames the AI has analysed so far (live, for the fps readout). */
        fun refreshCountersNow() { instance?.refreshCounters() }

        fun framesAnalysed(): Long = instance?.vision?.framesAnalysed?.get() ?: 0

        fun localCommand(p: JSONObject) { instance?.onCommand(p) }

        /** Show the live camera on the room phone's screen (null when the screen is not showing it). */
        fun attachPreview(provider: androidx.camera.core.Preview.SurfaceProvider?) {
            previewOwner = provider
            instance?.vision?.preview?.surfaceProvider = provider
        }

        /** Stop showing the camera, but only if [provider] is still the one showing it: when the screen is
         * recreated, the new screen attaches before the old one is disposed (that left the preview black). */
        fun detachPreview(provider: androidx.camera.core.Preview.SurfaceProvider) {
            if (previewOwner !== provider) return
            previewOwner = null
            instance?.vision?.preview?.surfaceProvider = null
        }

        @Volatile private var previewOwner: androidx.camera.core.Preview.SurfaceProvider? = null

        /** Zones drawn on this phone: used at once, saved, and sent to the family. */
        fun saveZones(zones: JSONArray) {
            val s = instance ?: return
            s.applyZones(zones)
            Thread { s.backend.putZones(zones) }.start()
        }

        fun start(context: Context) {
            context.startForegroundService(Intent(context, MonitorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MonitorService::class.java))
        }
    }
}
