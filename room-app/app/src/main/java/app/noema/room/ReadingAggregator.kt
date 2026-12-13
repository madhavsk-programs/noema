package app.noema.room

import org.json.JSONObject
import java.time.Instant
import kotlin.math.max
import kotlin.math.min

/**
 * Collects every audio and video observation during one minute and turns it into the
 * contract's `reading` payload. Thread-safe: audio and video arrive on different threads.
 *
 * Phase 1 heuristics (Phase 3 replaces them with proper models):
 *  - sleep_state: asleep if the minute was very still and quiet, otherwise awake
 *  - adult_present: two or more people in view (the baby + someone else)
 */
class ReadingAggregator {
    private val lock = Any()

    // audio
    private var audioSeconds = 0.0
    private var crySeconds = 0.0
    private var cryScoreSum = 0.0
    private var cryFrames = 0
    private var dbSum = 0.0
    private var dbFrames = 0
    private var coughs = 0

    // video
    private var frames = 0
    private var motionSum = 0.0
    private var babyFrames = 0
    private var adultFrames = 0
    private var blockedFrames = 0
    private var inCotFrames = 0
    private var cotKnownFrames = 0
    private var qualitySum = 0.0

    @Volatile var lightLux: Double? = null

    fun addAudio(seconds: Double, isCry: Boolean, cryScore: Double, decibels: Double): Unit = synchronized(lock) {
        audioSeconds += seconds
        if (isCry) {
            crySeconds += seconds
            cryScoreSum += cryScore
            cryFrames++
        }
        dbSum += decibels
        dbFrames++
    }

    fun addCough(): Unit = synchronized(lock) { coughs++ }

    fun addVideo(motion: Double, babyVisible: Boolean, adultPresent: Boolean, blocked: Boolean,
                 inCot: Boolean?, quality: Double): Unit = synchronized(lock) {
        frames++
        motionSum += motion
        if (babyVisible) babyFrames++
        if (adultPresent) adultFrames++
        if (blocked) blockedFrames++
        if (inCot != null) {
            cotKnownFrames++
            if (inCot) inCotFrames++
        }
        qualitySum += quality
    }

    /** Returns the payload for the minute starting at [windowStart] and resets the counters. */
    fun takeReading(windowStart: Instant): JSONObject = synchronized(lock) {
        val movement = if (frames > 0) motionSum / frames else 0.0
        val cry = min(crySeconds, 60.0)
        val noise = if (dbFrames > 0) dbSum / dbFrames else null
        val sleep = when {
            frames == 0 -> "unknown"
            cry < 1.0 && movement < STILL_MOTION && (noise ?: 0.0) < 50 -> "asleep"
            else -> "awake"
        }
        val videoQ = if (frames > 0) qualitySum / frames else 0.0
        val payload = JSONObject()
            .put("window_start", app.noema.room.net.Envelopes.iso(windowStart))
            .put("window_seconds", 60)
            .put("cry_seconds", round1(cry))
            .put("cough_count", coughs)
            .put("movement", round3(movement.coerceIn(0.0, 1.0)))
            .put("sleep_state", sleep)
            .put("baby_in_view", frac(babyFrames, frames))
            .put("adult_present", frac(adultFrames, frames))
            .put("quality", JSONObject()
                .put("video", round3(videoQ.coerceIn(0.0, 1.0)))
                .put("audio", if (audioSeconds > 0) 0.95 else 0.0)
                .put("camera_blocked", frames > 0 && blockedFrames > frames / 2))
        if (cryFrames > 0) payload.put("cry_intensity", round3((cryScoreSum / cryFrames).coerceIn(0.0, 1.0)))
        if (cotKnownFrames > 0) payload.put("baby_in_cot", frac(inCotFrames, cotKnownFrames))
        if (noise != null) payload.put("noise_db", round1(noise))
        lightLux?.let { payload.put("light_lux", round1(it)) }
        reset()
        return payload
    }

    private fun reset() {
        audioSeconds = 0.0; crySeconds = 0.0; cryScoreSum = 0.0; cryFrames = 0; dbSum = 0.0; dbFrames = 0; coughs = 0
        frames = 0; motionSum = 0.0; babyFrames = 0; adultFrames = 0; blockedFrames = 0
        inCotFrames = 0; cotKnownFrames = 0; qualitySum = 0.0
    }

    private fun frac(a: Int, b: Int) = if (b == 0) 0.0 else round3(a.toDouble() / max(1, b))
    private fun round1(x: Double) = Math.round(x * 10) / 10.0
    private fun round3(x: Double) = Math.round(x * 1000) / 1000.0

    companion object {
        const val STILL_MOTION = 0.02
    }
}
