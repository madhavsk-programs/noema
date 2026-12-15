package app.noema.room.vision

import android.graphics.RectF
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Asleep / stirring / awake, from eyes (when the face is visible), movement and crying.
 * Falling asleep must hold for 2 minutes; waking up is reported within ~20 s.
 */
class SleepTracker(private val onChange: (asleep: Boolean) -> Unit) {
    private val motion = ArrayDeque<Pair<Long, Double>>()      // per frame
    private val eyes = ArrayDeque<Pair<Long, Boolean>>()       // per face analysis: closed?
    @Volatile private var lastCryMs = 0L
    private var candidate = "unknown"
    private var candidateSince = 0L
    private var lastEval = 0L

    @Volatile var state: String = "unknown"
        private set

    fun onMotion(m: Double, now: Long) { motion.addLast(now to m); trim(motion, now, 180_000) }
    fun onEyes(closed: Boolean, now: Long) { eyes.addLast(now to closed); trim(eyes, now, 60_000) }
    fun onCry(now: Long) { lastCryMs = now }

    /** No baby to judge (camera blocked, nobody in the cot): forget the evidence; sleep is unknown. */
    fun unknown() {
        if (state == "unknown" && motion.isEmpty()) return
        val wasAsleep = state == "asleep" || state == "stirring"
        motion.clear(); eyes.clear()
        candidate = "unknown"; state = "unknown"
        if (wasAsleep) onChange(false)
    }

    fun evaluate(now: Long) {
        if (now - lastEval < 5_000) return
        lastEval = now
        val m3 = motion.filter { now - it.first < 180_000 }.map { it.second }
        val m1 = motion.filter { now - it.first < 60_000 }.map { it.second }
        if (m1.isEmpty()) return
        val eyeSamples = eyes.filter { now - it.first < 60_000 }
        val closedRatio = if (eyeSamples.size >= 5) eyeSamples.count { it.second }.toDouble() / eyeSamples.size else null
        val next = when {
            now - lastCryMs < 30_000 -> "awake"
            closedRatio != null && closedRatio >= 0.8 && m1.average() < 0.06 -> "asleep"
            closedRatio != null && closedRatio < 0.3 -> "awake"
            m3.average() < 0.02 -> "asleep"
            m1.average() < 0.06 -> "stirring"
            else -> "awake"
        }
        if (next != candidate) { candidate = next; candidateSince = now }
        val hold = if (candidate == "asleep") 120_000 else 20_000
        if (candidate != state && now - candidateSince >= hold) {
            val wasAsleep = state == "asleep" || state == "stirring"
            state = candidate
            val nowAsleep = state == "asleep" || state == "stirring"
            if (wasAsleep != nowAsleep && !(state == "stirring" && !wasAsleep)) onChange(state == "asleep")
        }
    }

    private fun <T> trim(q: ArrayDeque<Pair<Long, T>>, now: Long, keepMs: Long) {
        while (q.isNotEmpty() && now - q.first.first > keepMs) q.removeFirst()
    }
}

/**
 * Breathing rate from the tiny brightness changes chest movement causes in a region of the
 * picture (no wearable). Works only when the baby is still and well lit; returns a quality
 * score so poor estimates are ignored. Not a medical measurement.
 */
class BreathingEstimator {
    private val samples = ArrayDeque<Pair<Long, Double>>()  // (ms, mean luma of the chest region)

    /** Average brightness of [roiSensor] (normalised, sensor orientation) in the Y plane. */
    fun sample(frame: Frame, roiSensor: RectF, now: Long) {
        val y = frame.plane(0)
        val l = (roiSensor.left * frame.width).toInt().coerceIn(0, frame.width - 1)
        val r = (roiSensor.right * frame.width).toInt().coerceIn(l + 1, frame.width)
        val t = (roiSensor.top * frame.height).toInt().coerceIn(0, frame.height - 1)
        val b = (roiSensor.bottom * frame.height).toInt().coerceIn(t + 1, frame.height)
        var sum = 0L
        var n = 0
        var row = t
        while (row < b) {
            var col = l
            while (col < r) {
                val i = row * y.rowStride + col * y.pixelStride
                if (i < y.buffer.limit()) { sum += y.buffer.get(i).toInt() and 0xFF; n++ }
                col += 4
            }
            row += 4
        }
        if (n == 0) return
        samples.addLast(now to sum.toDouble() / n)
        while (samples.isNotEmpty() && now - samples.first.first > 30_000) samples.removeFirst()
    }

    fun reset() = samples.clear()

    /** (breaths per minute, quality 0..1) from the last ~30 s, or null if not enough data. */
    fun estimate(): Pair<Double, Double>? {
        if (samples.size < 100) return null
        val t0 = samples.first.first
        val span = samples.last.first - t0
        if (span < 20_000) return null
        // resample to 10 Hz
        val n = (span / 100).toInt()
        val sig = DoubleArray(n)
        val it = samples.iterator()
        var prev = it.next()
        var next = if (it.hasNext()) it.next() else prev
        for (k in 0 until n) {
            val tk = t0 + k * 100L
            while (next.first < tk && it.hasNext()) { prev = next; next = it.next() }
            sig[k] = if (next.first == prev.first) next.second
            else prev.second + (next.second - prev.second) * (tk - prev.first) / (next.first - prev.first)
        }
        // remove slow drift (3 s moving average), then normalise
        val w = 30
        val detr = DoubleArray(n) { k ->
            val a = maxOf(0, k - w / 2); val b = minOf(n, k + w / 2)
            sig[k] - sig.copyOfRange(a, b).average()
        }
        val mean = detr.average()
        val sd = sqrt(detr.sumOf { (it - mean) * (it - mean) } / n)
        if (sd < 1e-3) return null
        // autocorrelation peak for 18..75 breaths/min (lag 0.8..3.3 s)
        var bestLag = -1
        var best = 0.0
        for (lag in 8..33) {
            var s = 0.0
            for (k in 0 until n - lag) s += (detr[k] - mean) * (detr[k + lag] - mean)
            val r = s / ((n - lag) * sd * sd)
            if (r > best) { best = r; bestLag = lag }
        }
        if (bestLag < 0) return null
        return 60.0 / (bestLag / 10.0) to best.coerceIn(0.0, 1.0)
    }
}

/** Maps a box in upright normalised coordinates to the camera sensor's orientation. */
fun uprightToSensor(r: RectF, rotation: Int): RectF = when (((rotation % 360) + 360) % 360) {
    90 -> RectF(r.top, 1 - r.right, r.bottom, 1 - r.left)
    180 -> RectF(1 - r.right, 1 - r.bottom, 1 - r.left, 1 - r.top)
    270 -> RectF(1 - r.bottom, r.left, 1 - r.top, r.right)
    else -> RectF(r)
}

/** The chest: middle of the baby's box, below the head. */
fun chestRegion(baby: RectF): RectF = RectF(
    baby.left + baby.width() * 0.3f, baby.top + baby.height() * 0.35f,
    baby.right - baby.width() * 0.3f, baby.top + baby.height() * 0.75f,
)

@Suppress("unused")
private fun closeTo(a: Double, b: Double) = abs(a - b) < 1e-9
