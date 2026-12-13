package app.noema.room.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.google.mediapipe.tasks.audio.audioclassifier.AudioClassifier
import com.google.mediapipe.tasks.audio.core.RunningMode
import com.google.mediapipe.tasks.components.containers.AudioData
import com.google.mediapipe.tasks.core.BaseOptions
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Listens continuously with YAMNet (on the phone, nothing is recorded or uploaded) and reports:
 *  - every ~1 s window: is it crying, cry score, loudness  -> reading aggregator
 *  - cry episodes with start/end (needs 2 of 3 crying windows to start, 6 quiet windows to end)
 *  - coughs, smoke alarms and breaking glass
 *
 * pause()/resume() release the microphone while live video uses it.
 */
class SoundWatcher(context: Context, private val listener: Listener) {

    interface Listener {
        fun onWindow(seconds: Double, isCry: Boolean, cryScore: Double, decibels: Double)
        fun onCryStart(score: Double, pitchHz: Double?)
        fun onCryEnd(durationSeconds: Double, meanScore: Double, pitchHz: Double?)
        fun onCough(score: Double)
        fun onDangerousSound(label: String, score: Double, decibels: Double)
    }

    private val classifier: AudioClassifier = AudioClassifier.createFromOptions(
        context,
        AudioClassifier.AudioClassifierOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
            .setRunningMode(RunningMode.AUDIO_CLIPS)
            .setMaxResults(12)
            .build(),
    )

    /** Raw 16 kHz mono samples after each window, for the Rewind recorder. */
    @Volatile var pcmTap: ((FloatArray) -> Unit)? = null

    @Volatile private var running = false
    @Volatile private var paused = false
    private var thread: Thread? = null

    // cry episode state
    private val recent = ArrayDeque<Boolean>()
    private var crying = false
    private var quietWindows = 0
    private var episodeSeconds = 0.0
    private var episodeScoreSum = 0.0
    private var episodeWindows = 0
    private val episodePitch = ArrayList<Double>()
    private val lastFired = HashMap<String, Long>()

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "noema-sound").apply { start() }
    }

    fun stop() {
        running = false
        thread?.join(1500)
        classifier.close()
    }

    fun pause() { paused = true }
    fun resume() { paused = false }

    @SuppressLint("MissingPermission") // checked before the service starts
    private fun loop() {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val samples = FloatArray(WINDOW)
        val format = AudioData.AudioDataFormat.builder().setNumOfChannels(1).setSampleRate(RATE.toFloat()).build()
        var record: AudioRecord? = null
        while (running) {
            if (paused) {
                record?.run { stop(); release() }
                record = null
                Thread.sleep(300)
                continue
            }
            if (record == null) {
                record = AudioRecord(
                    MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_FLOAT, max(minBuf, WINDOW * 4 * 2),
                )
                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    Log.w(TAG, "microphone not available, retrying")
                    record.release(); record = null
                    Thread.sleep(2000)
                    continue
                }
                record.startRecording()
            }
            var read = 0
            while (read < WINDOW && running && !paused) {
                val n = record.read(samples, read, WINDOW - read, AudioRecord.READ_BLOCKING)
                if (n <= 0) break
                read += n
            }
            if (read < WINDOW) continue
            pcmTap?.let { tap -> runCatching { tap(samples.copyOf()) } }
            runCatching { classify(samples, format) }.onFailure { Log.w(TAG, "classify failed", it) }
        }
        record?.run { stop(); release() }
    }

    private fun classify(samples: FloatArray, format: AudioData.AudioDataFormat) {
        val db = decibels(samples)
        val data = AudioData.create(format, WINDOW)
        data.load(samples)
        val result = classifier.classify(data)
        val scores = HashMap<String, Float>()
        for (r in result.classificationResults()) {
            for (c in r.classifications()) for (cat in c.categories()) {
                scores[cat.categoryName()] = max(scores[cat.categoryName()] ?: 0f, cat.score())
            }
        }
        val cryScore = max(scores["Baby cry, infant cry"] ?: 0f, scores["Crying, sobbing"] ?: 0f).toDouble()
        val isCry = cryScore >= CRY_THRESHOLD
        listener.onWindow(WINDOW_SECONDS, isCry, cryScore, db)
        if (isCry) pitch(samples)?.let { episodePitch += it }
        trackEpisode(isCry, cryScore)

        (scores["Cough"] ?: 0f).let { if (it >= 0.5f && cooled("cough", 20_000)) listener.onCough(it.toDouble()) }
        val alarm = max(scores["Smoke detector, smoke alarm"] ?: 0f, scores["Fire alarm"] ?: 0f)
        if (alarm >= 0.4f && cooled("smoke_alarm", 60_000)) listener.onDangerousSound("smoke_alarm", alarm.toDouble(), db)
        val glass = scores["Shatter"] ?: 0f
        if (glass >= 0.4f && cooled("glass_break", 60_000)) listener.onDangerousSound("glass_break", glass.toDouble(), db)
    }

    private fun trackEpisode(isCry: Boolean, score: Double) {
        recent.addLast(isCry)
        while (recent.size > 3) recent.removeFirst()
        if (!crying) {
            if (recent.count { it } >= 2) {
                crying = true
                quietWindows = 0
                episodeSeconds = WINDOW_SECONDS * recent.count { it }
                episodeScoreSum = score
                episodeWindows = 1
                listener.onCryStart(score, medianPitch())
            }
            return
        }
        if (isCry) {
            quietWindows = 0
            episodeSeconds += WINDOW_SECONDS
            episodeScoreSum += score
            episodeWindows++
        } else if (++quietWindows >= 6) {
            crying = false
            recent.clear()
            listener.onCryEnd(episodeSeconds, episodeScoreSum / max(1, episodeWindows), medianPitch())
            episodePitch.clear()
        }
    }

    private fun medianPitch(): Double? = episodePitch.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }

    /**
     * Fundamental frequency of the loudest 2048-sample chunk, by autocorrelation in the
     * infant-cry range (~250-800 Hz). Higher, strained pitch is one of the cry features
     * linked with pain in the research literature; used only as a supporting signal.
     */
    private fun pitch(s: FloatArray): Double? {
        val n = 2048
        var bestStart = 0
        var bestEnergy = 0.0
        var start = 0
        while (start + n <= s.size) {
            var e = 0.0
            for (i in start until start + n step 4) e += s[i] * s[i]
            if (e > bestEnergy) { bestEnergy = e; bestStart = start }
            start += n / 2
        }
        val minLag = RATE / 800
        val maxLag = RATE / 250
        var bestLag = -1
        var best = 0.0
        var zero = 0.0
        for (i in bestStart until bestStart + n) zero += s[i] * s[i]
        if (zero <= 1e-6) return null
        for (lag in minLag..maxLag) {
            var acc = 0.0
            for (i in bestStart until bestStart + n - lag) acc += s[i] * s[i + lag]
            val r = acc / zero
            if (r > best) { best = r; bestLag = lag }
        }
        return if (bestLag > 0 && best > 0.3) RATE.toDouble() / bestLag else null
    }

    private fun cooled(key: String, ms: Long): Boolean {
        val now = System.currentTimeMillis()
        if (now - (lastFired[key] ?: 0L) < ms) return false
        lastFired[key] = now
        return true
    }

    private fun decibels(s: FloatArray): Double {
        var sum = 0.0
        for (v in s) sum += v * v
        val rms = sqrt(sum / s.size)
        // dBFS shifted so a quiet room reads ~30-35 and a crying baby ~70 (uncalibrated phone mic)
        return (20 * log10(max(rms, 1e-6)) + 94).coerceIn(0.0, 130.0)
    }

    companion object {
        private const val TAG = "NoemaSound"
        const val MODEL = "yamnet.tflite"
        private const val RATE = 16_000
        private const val WINDOW = 15_600 // YAMNet input: 0.975 s at 16 kHz
        private const val WINDOW_SECONDS = 0.975
        private const val CRY_THRESHOLD = 0.3
    }
}
