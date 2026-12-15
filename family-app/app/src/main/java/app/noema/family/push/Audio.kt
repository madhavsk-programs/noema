package app.noema.family.push

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import app.noema.family.data.AppState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** Plays audio from the backend (natural voice, voice notes, the parent's recordings). */
object AudioOut {
    private var player: MediaPlayer? = null
    private lateinit var app: Context
    @Volatile var playing = false
        private set

    fun init(context: Context) { app = context.applicationContext }

    fun play(bytes: ByteArray, ext: String = "mp3", onDone: () -> Unit = {}) {
        stop()
        val f = File(app.cacheDir, "noema_play.$ext").apply { writeBytes(bytes) }
        player = MediaPlayer().apply {
            setDataSource(f.absolutePath)
            setOnCompletionListener { playing = false; onDone() }
            setOnErrorListener { _, _, _ -> playing = false; onDone(); true }
            prepare()
            start()
        }
        playing = true
    }

    fun stop() {
        runCatching { player?.stop() }
        player?.release()
        player = null
        playing = false
    }
}

/** Records a voice note or a soothing clip (AAC in .m4a). Needs RECORD_AUDIO. */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private val file = File(context.cacheDir, "noema_rec.m4a")
    private var started = 0L
    val seconds: Long get() = if (recorder == null) 0 else (System.currentTimeMillis() - started) / 1000

    fun start(): Boolean = runCatching {
        file.delete()
        recorder = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()).apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioSamplingRate(44_100)
            setAudioEncodingBitRate(64_000)
            setAudioChannels(1)
            setOutputFile(file.absolutePath)
            prepare()
            start()
        }
        started = System.currentTimeMillis()
        true
    }.getOrElse { recorder?.release(); recorder = null; false }

    /** Stops and returns the recording (null if it was too short or failed). */
    fun stop(): ByteArray? {
        val r = recorder ?: return null
        recorder = null
        val long = System.currentTimeMillis() - started >= 800
        runCatching { r.stop() }
        r.release()
        return if (long && file.exists()) file.readBytes() else null
    }
}

/**
 * Natural voice: stories, answers and voice notes are read with the ElevenLabs voice from the
 * backend when it is set up (and the person wants it); otherwise with the phone's own voice.
 */
object NaturalVoice {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun say(text: String) {
        val api = AppState.api
        val available = AppState.ui.value.voice?.optBoolean("natural_voice") == true && AppState.session.naturalVoice
        if (api == null || !available) return Speaker.say(text)
        scope.launch {
            runCatching { api.speak(text) }.onSuccess { AudioOut.play(it) }.onFailure { Speaker.say(text) }
        }
    }

    fun stop() { AudioOut.stop(); Speaker.stop() }
}
