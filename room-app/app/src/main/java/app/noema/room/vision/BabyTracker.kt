package app.noema.room.vision

import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/**
 * Keeps one steady track of the baby across frames (ByteTrack idea, single target):
 *  1. match the track to a high-confidence baby candidate by overlap (IoU),
 *  2. if none, keep it alive with a low-confidence candidate that overlaps well,
 *  3. only then count a miss. The track is "lost" after [lostAfterMs] without matches.
 * This stops brief detector misses (a blanket, a turn, a hand in front) from looking like
 * the baby disappeared.
 */
class BabyTracker(private val lostAfterMs: Long = 10_000, private val confirmMs: Long = CONFIRM_MS,
                  private val reacquireMs: Long = 2_000) {

    data class Candidate(val box: RectF, val score: Float)

    /** Smoothed box in upright normalised coordinates (0..1), or null when no track. */
    var box: RectF? = null
        private set
    var lastSeenMs = 0L
        private set
    private var hits = 0
    private var firstSeenMs = 0L

    /**
     * A track counts as the baby only after it has been seen steadily for 20 s: a parent walking past the
     * camera (with no doll or teddy in view, people are candidates too) must not become "the baby".
     */
    val confirmed: Boolean get() = box != null && hits >= (if (confirmMs < CONFIRM_MS) 3 else 8) && lastSeenMs - firstSeenMs >= confirmMs

    fun isLost(nowMs: Long) = box == null || nowMs - lastSeenMs > lostAfterMs

    /** Candidates must be in normalised coordinates. Returns the matched candidate, if any. */
    fun update(high: List<Candidate>, low: List<Candidate>, nowMs: Long): Candidate? {
        val current = box
        val match = if (current == null) {
            high.firstOrNull() // callers order candidates by preference (doll/teddy, then smallest person)
        } else {
            high.filter { iou(it.box, current) > 0.2f }.maxByOrNull { iou(it.box, current) }
                ?: low.filter { iou(it.box, current) > 0.4f }.maxByOrNull { iou(it.box, current) }
                ?: if (nowMs - lastSeenMs > reacquireMs) high.firstOrNull() else null // re-acquire
        }
        if (match != null) {
            if (current == null) firstSeenMs = nowMs
            box = current?.let { smooth(it, match.box) } ?: RectF(match.box)
            lastSeenMs = nowMs
            hits++
        } else if (current != null && nowMs - lastSeenMs > lostAfterMs * 3) {
            box = null // long gone: start fresh next time
            hits = 0
        }
        return match
    }

    private fun smooth(a: RectF, b: RectF, k: Float = 0.5f) = RectF(
        a.left + (b.left - a.left) * k, a.top + (b.top - a.top) * k,
        a.right + (b.right - a.right) * k, a.bottom + (b.bottom - a.bottom) * k,
    )

    companion object {
        const val CONFIRM_MS = 20_000L

        fun iou(a: RectF, b: RectF): Float {
            val ix = max(0f, min(a.right, b.right) - max(a.left, b.left))
            val iy = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
            val inter = ix * iy
            val union = a.width() * a.height() + b.width() * b.height() - inter
            return if (union <= 0f) 0f else inter / union
        }
    }
}
