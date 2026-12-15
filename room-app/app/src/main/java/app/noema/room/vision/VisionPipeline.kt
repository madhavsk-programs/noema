package app.noema.room.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import android.view.Surface
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import org.json.JSONArray
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Camera (or recorded video) pipeline on the room phone. Each frame:
 *  - motion (difference with the previous frame) and brightness, from the Y plane
 *  - ~4 times a second: object detection (EfficientDet-Lite0, COCO classes) to find the baby
 *    (a person or a doll/teddy), other people, and dangerous objects (knife, scissors)
 *  - danger-zone and cot-zone checks against the zones drawn in the parent app
 *  - the frame is then offered to every [FrameSink] (live video, Rewind recorder)
 * Nothing is uploaded here.
 */
/** The demo baby is a plush toy (a dog), locked in: see [VisionPipeline.tracker]. */
const val BABY_IS_TOY = true

/** COCO classes a plush toy is read as. */
val TOY_CLASSES = setOf("teddy bear", "dog", "cat", "bear", "sheep")

class VisionPipeline(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val listener: Listener,
) {
    interface Listener {
        fun onFrame(motion: Double, babyVisible: Boolean, adultPresent: Boolean, blocked: Boolean,
                    inCot: Boolean?, quality: Double)
        fun onCameraBlocked(blocked: Boolean)
        fun onZone(zoneId: String, zoneName: String, zoneKind: String, entered: Boolean, confidence: Double)
        fun onHazard(label: String, distance: Double, confidence: Double)
        /** out_of_view, back_in_view, out_of_cot, in_cot, baby_alone, adult_returned */
        fun onPresence(what: String, confidence: Double, aloneSeconds: Double? = null)
        /** sleep_start, wake, face_covered, face_visible, breathing_irregular, smile */
        fun onBody(what: String, confidence: Double, breathingRpm: Double? = null)
        fun onBreathing(rpm: Double, quality: Double)
        fun onUnknownAdult(bestMatch: Double)
        fun onEnrolled(name: String, samples: Int)
    }

    fun interface FrameSink { fun onFrame(frame: Frame) }

    /** What the AI sees right now, in upright normalised coordinates (0..1), drawn on the camera screen. */
    data class Overlay(
        val baby: RectF? = null,
        val adults: List<RectF> = emptyList(),
        val hazards: List<Pair<String, RectF>> = emptyList(),
        val chest: RectF? = null,
        val breathingRpm: Double? = null,
        val faceCovered: Boolean = false,
        val blocked: Boolean = false,
        val motion: Float = 0f,
        val sleep: String = "unknown",
        val dangerZoneHit: String? = null,
    )

    val sinks = CopyOnWriteArrayList<FrameSink>()
    @Volatile var zones: List<Zone> = emptyList()
    val framesAnalysed = AtomicLong(0)

    /** The most recent upright frame seen by the detector (for event snapshots). */
    @Volatile var lastBitmap: Bitmap? = null
        private set

    @Volatile var source: String = "camera"
        private set
    @Volatile var sourceFile: String? = null
        private set

    /** Live camera preview for the room phone's own screen (bound with the analysis, both landscape). */
    val preview: Preview = Preview.Builder()
        .setTargetRotation(Surface.ROTATION_90)
        .setResolutionSelector(ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build())
        .build()

    private val executor = Executors.newSingleThreadExecutor()
    private var detector: ObjectDetector? = null
    private var provider: ProcessCameraProvider? = null
    private var fileSource: VideoFileSource? = null
    private val frameLock = Any()

    private var prevGrid: IntArray? = null
    private var lastDetectAt = 0L
    private var babyVisible = false
    private var adultPresent = false
    private var babyCenter: Pair<Double, Double>? = null
    private val hazardStreak = HashMap<String, Int>()
    private val lastHazardAt = HashMap<String, Long>()
    private val zoneInside = HashMap<String, Boolean>()
    private val zoneStreak = HashMap<String, Int>()
    private var darkSince = 0L
    private var brightSince = 0L
    private var blocked = false

    // ---- Phase 3 perception
    // The demo baby is a plush toy: only a toy is ever "the baby" (people are always adults), it locks on in
    // 3 s instead of 20, and it stays locked through 20 s of missed detections (a hand passing in front).
    private val tracker = if (BABY_IS_TOY) BabyTracker(lostAfterMs = 20_000, confirmMs = 3_000) else BabyTracker()
    private var faces: FaceAnalyzer? = null
    var known: KnownPeople? = null
        private set
    val sleep = SleepTracker { asleep -> listener.onBody(if (asleep) "sleep_start" else "wake", 0.8) }
    private val breathing = BreathingEstimator()
    @Volatile var aloneMinutes: Double = 5.0
    @Volatile var breathingRpm: Double? = null
        private set
    private var babyBox: RectF? = null
    private var lastDetLog = 0L
    private var lastFaceAt = 0L
    private var lastBabyFaceAt = 0L
    private var lastSmileAt = 0L
    private var faceSignMax = 0
    private var everSeen = false
    private var outOfViewSent = false
    private var outsideCotSince = 0L
    private var insideCotSince = 0L
    private var outOfCotSent = false
    private var aloneSince = 0L
    private var adultSince = 0L
    private var aloneSent = false
    private var coveredSent = false
    private var recentMotion = 0.0
    private var lastBreathEval = 0L
    private var irregularStreak = 0
    private var lastIrregularAt = 0L
    private var unknownStreak = 0
    private var lastUnknownAt = 0L
    @Volatile private var enrollName: String? = null
    private var enrollCount = 0

    /** The highest FLACC-style face sign (0..2) seen since the last call (once a minute). */
    fun takeFaceSign(): Int = synchronized(frameLock) { faceSignMax.also { faceSignMax = 0 } }

    /** Learn a caregiver's face: they look at the room phone for a few seconds. */
    fun startEnrolment(name: String) { enrollCount = 0; enrollName = name.trim() }

    data class Zone(val id: String, val name: String, val kind: String, val xs: DoubleArray, val ys: DoubleArray) {
        fun contains(x: Double, y: Double): Boolean {
            var inside = false
            var j = xs.size - 1
            for (i in xs.indices) {
                if ((ys[i] > y) != (ys[j] > y) && x < (xs[j] - xs[i]) * (y - ys[i]) / (ys[j] - ys[i]) + xs[i]) inside = !inside
                j = i
            }
            return inside
        }

        companion object {
            fun parse(arr: JSONArray): List<Zone> = (0 until arr.length()).mapNotNull { i ->
                runCatching {
                    val z = arr.getJSONObject(i)
                    val pts = z.getJSONArray("polygon")
                    Zone(z.getString("zone_id"), z.getString("name"), z.getString("kind"),
                        DoubleArray(pts.length()) { pts.getJSONObject(it).getDouble("x") },
                        DoubleArray(pts.length()) { pts.getJSONObject(it).getDouble("y") })
                }.getOrNull()
            }
        }
    }

    fun start() {
        detector = ObjectDetector.createFromOptions(
            context,
            ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
                .setRunningMode(RunningMode.IMAGE)
                .setScoreThreshold(0.2f) // low scores are kept to bridge brief misses (tracker)
                // Only what NOEMA uses, so chairs and laptops in a busy room don't push a small toy out of the results.
                .setCategoryAllowlist(listOf("person", "knife", "scissors") + TOY_CLASSES)
                .setMaxResults(25)
                .build(),
        )
        faces = runCatching { FaceAnalyzer(context) }.onFailure { Log.w(TAG, "face analysis off", it) }.getOrNull()
        known = runCatching { KnownPeople(context, File(context.filesDir, "known_people.json")) }
            .onFailure { Log.w(TAG, "caregiver recognition off", it) }.getOrNull()
        useCamera()
    }

    /** Analyse the real camera (default). */
    fun useCamera() {
        fileSource?.stop()
        fileSource = null
        source = "camera"
        sourceFile = null
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val p = future.get()
            provider = p
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(ResolutionStrategy(Size(640, 480),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build()
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setTargetRotation(Surface.ROTATION_90) // the room phone runs in landscape
                .build()
            analysis.setAnalyzer(executor) { image ->
                if (source == "camera") process(CameraFrame(image))
                image.close()
            }
            p.unbindAll()
            p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        }, ContextCompat.getMainExecutor(context))
    }

    /** Analyse a recorded video file from the app's `videos/` folder instead of the camera (demo / testing). */
    fun useFile(name: String): Boolean {
        val file = File(videosDir(context), name)
        if (!file.exists()) return false
        runCatching { provider?.unbindAll() }
        fileSource?.stop()
        source = "file"
        sourceFile = name
        prevGrid = null
        fileSource = VideoFileSource(file) { frame -> process(frame) }.also { it.start() }
        return true
    }

    fun stop() {
        fileSource?.stop()
        runCatching { provider?.unbindAll() }
        executor.shutdown()
        detector?.close()
        faces?.close()
        known?.close()
    }

    private fun process(frame: Frame) = synchronized(frameLock) {
        runCatching { analyze(frame) }.onFailure { Log.w(TAG, "frame", it) }
        for (s in sinks) runCatching { s.onFrame(frame) }.onFailure { Log.w(TAG, "sink", it) }
    }

    private fun analyze(frame: Frame) {
        framesAnalysed.incrementAndGet()
        val now = System.currentTimeMillis()
        val (grid, mean, std) = lumaGrid(frame)
        val motion = prevGrid?.let { prev ->
            var diff = 0L
            for (i in grid.indices) diff += abs(grid[i] - prev[i])
            (diff.toDouble() / grid.size / 255.0 * 4).coerceIn(0.0, 1.0)
        } ?: 0.0
        prevGrid = grid

        updateBlocked(mean, std, now)
        recentMotion = recentMotion * 0.9 + motion * 0.1
        overlayFlow.value = overlayFlow.value.copy(motion = recentMotion.toFloat().coerceIn(0f, 1f), blocked = blocked,
            sleep = sleep.state, breathingRpm = breathingRpm)
        // Sleep is judged only from the baby: with the camera blocked or no baby in view, stillness means
        // nothing (an empty cot is perfectly still), so the state goes back to "unknown".
        if (!blocked && tracker.confirmed && now - tracker.lastSeenMs < 10_000) {
            sleep.onMotion(motion, now)
            sleep.evaluate(now)
        } else if (blocked || now - tracker.lastSeenMs > 60_000) {
            sleep.unknown()
        }
        trackBreathing(frame, motion, now)

        if (!blocked && now - lastDetectAt >= DETECT_EVERY_MS) {
            lastDetectAt = now
            detect(frame, now)
        }

        val cotZones = zones.filter { it.kind == "cot" }
        val inCot = babyCenter?.let { (x, y) -> if (cotZones.isEmpty()) null else cotZones.any { it.contains(x, y) } }
        val quality = when {
            blocked -> 0.05
            mean < 30 -> 0.5
            else -> 0.9
        }
        listener.onFrame(motion, babyVisible && !blocked, adultPresent && !blocked, blocked, inCot, quality)
    }

    private fun updateBlocked(mean: Double, std: Double, now: Long) {
        val dark = mean < 15 && std < 8
        if (dark) {
            brightSince = 0
            if (darkSince == 0L) darkSince = now
            // Slow to decide "blocked", quicker to clear: a dim room must not flip it every minute.
            if (!blocked && now - darkSince > 15_000) { blocked = true; listener.onCameraBlocked(true) }
        } else {
            darkSince = 0
            if (brightSince == 0L) brightSince = now
            if (blocked && now - brightSince > 5_000) { blocked = false; listener.onCameraBlocked(false) }
        }
    }

    private fun detect(frame: Frame, now: Long) {
        val det = detector ?: return
        val bmp = upright(frame.toBitmap(), frame.rotation)
        lastBitmap = bmp
        val result = det.detect(BitmapImageBuilder(bmp).build())
        val w = bmp.width.toDouble()
        val h = bmp.height.toDouble()
        fun norm(r: RectF) = RectF((r.left / w).toFloat(), (r.top / h).toFloat(), (r.right / w).toFloat(), (r.bottom / h).toFloat())
        fun area(r: RectF) = r.width() * r.height()
        val persons = ArrayList<Pair<RectF, Float>>()
        val dolls = ArrayList<Pair<RectF, Float>>()
        val hazards = ArrayList<Triple<String, RectF, Float>>()
        if (now - lastDetLog > 2_000) {  // what the detector sees (adb logcat -s NoemaVision), to tune the plush
            lastDetLog = now
            Log.i(TAG, "seen: " + result.detections().joinToString { d -> d.categories().joinToString("/") {
                "${it.categoryName()}:${"%.2f".format(it.score())}" } + "@" + norm(d.boundingBox()).let { b -> "%.2f,%.2f,%.2f,%.2f".format(b.left, b.top, b.right, b.bottom) } })
        }
        for (d in result.detections()) {
            val cat = d.categories().firstOrNull() ?: continue
            when (cat.categoryName()) {
                "person" -> persons += norm(d.boundingBox()) to cat.score()
                in TOY_CLASSES -> dolls += norm(d.boundingBox()) to cat.score()
                "knife", "scissors" -> if (cat.score() >= 0.45f) hazards += Triple(cat.categoryName(), d.boundingBox(), cat.score())
            }
        }
        // A plush far away is small in the whole frame: when none was found, look again in an enlarged crop of the
        // cot zone (where the baby should be) and map what is found back to the whole frame.
        if (BABY_IS_TOY && dolls.none { it.second >= 0.25f }) {
            zones.firstOrNull { it.kind == "cot" }?.let { cot ->
                val m = 0.12
                val l = (cot.xs.minOrNull()!! - m).coerceIn(0.0, 1.0); val r = (cot.xs.maxOrNull()!! + m).coerceIn(0.0, 1.0)
                val t = (cot.ys.minOrNull()!! - m).coerceIn(0.0, 1.0); val b = (cot.ys.maxOrNull()!! + m).coerceIn(0.0, 1.0)
                val cx = (l * w).toInt(); val cy = (t * h).toInt()
                val cw = ((r - l) * w).toInt(); val ch = ((b - t) * h).toInt()
                if (cw > 32 && ch > 32 && (cw < w * 0.9 || ch < h * 0.9)) runCatching {
                    val crop = Bitmap.createBitmap(bmp, cx, cy, cw, ch)
                    for (d in det.detect(BitmapImageBuilder(crop).build()).detections()) {
                        val cat = d.categories().firstOrNull() ?: continue
                        if (cat.categoryName() !in TOY_CLASSES) continue
                        val bb = d.boundingBox()
                        dolls += RectF(((cx + bb.left) / w).toFloat(), ((cy + bb.top) / h).toFloat(),
                            ((cx + bb.right) / w).toFloat(), ((cy + bb.bottom) / h).toFloat()) to cat.score()
                    }
                }.onFailure { Log.w(TAG, "cot crop", it) }
            }
        }
        // Baby candidates in order of preference: a doll/teddy, then the smallest person who could be a baby:
        // not adult-sized, not standing upright, and inside the cot if a cot zone is drawn. Without this, a
        // parent alone in view became "the baby" (and the "baby alone" alert fired).
        val cotZones = zones.filter { it.kind == "cot" }
        fun babyLike(r: RectF): Boolean {
            if (area(r) > 0.25f || r.height() > r.width() * 1.8f) return false
            return cotZones.isEmpty() || cotZones.any { it.contains(r.centerX().toDouble(), r.centerY().toDouble()) }
        }
        val toyFloor = if (BABY_IS_TOY) 0.25f else 0.35f  // a plush dog scores lower than a teddy
        // The plush is often read as a small "person". With a cot zone drawn, a small person-shaped thing inside it
        // is the plush; and once a toy reading has started the track, a person box on the same spot keeps it going.
        fun inCot(r: RectF) = cotZones.any { it.contains(r.centerX().toDouble(), r.centerY().toDouble()) }
        // With a cot zone, only what is inside it can be the baby (a toy elsewhere, or a person, never is).
        val plushAsPerson: (RectF) -> Boolean = { r -> BABY_IS_TOY && cotZones.isNotEmpty() && inCot(r) && area(r) < 0.15f }
        val toys = if (BABY_IS_TOY && cotZones.isNotEmpty()) dolls.filter { inCot(it.first) } else dolls
        val high = toys.filter { it.second >= toyFloor }.sortedByDescending { area(it.first) } +
            (if (BABY_IS_TOY) persons.filter { it.second >= 0.25f && cotZones.isNotEmpty() && inCot(it.first) && area(it.first) < 0.15f }
             else persons.filter { it.second >= 0.4f && babyLike(it.first) }.sortedBy { area(it.first) })
        val low = (toys + (if (BABY_IS_TOY) persons.filter { plushAsPerson(it.first) } else persons)).filter { it.second < toyFloor }
        val match = tracker.update(high.map { BabyTracker.Candidate(it.first, it.second) },
            low.map { BabyTracker.Candidate(it.first, it.second) }, now)
        babyBox = if (tracker.isLost(now) || !tracker.confirmed) null else tracker.box
        babyVisible = babyBox != null && now - tracker.lastSeenMs < 1500
        val bb = babyBox
        // Adults: confident people who are not the tracked baby (and bigger than it).
        adultPresent = persons.filter { it.second >= 0.4f }.any { (box, _) ->
            if (BABY_IS_TOY) return@any bb == null || BabyTracker.iou(box, bb) < 0.3f && !(cotZones.isNotEmpty() && inCot(box) && area(box) < 0.15f)
            bb == null || (BabyTracker.iou(box, bb) < 0.3f && area(box) > area(bb) * 1.2f) || match?.box?.let { area(box) > area(it) * 1.2f && BabyTracker.iou(box, it) < 0.3f } == true
        }
        babyCenter = bb?.let { it.centerX().toDouble() to it.centerY().toDouble() }

        if (faces != null && now - lastFaceAt >= FACE_EVERY_MS) {
            lastFaceAt = now
            runCatching { analyzeFaces(bmp, now) }.onFailure { Log.w(TAG, "faces", it) }
        }
        updatePresence(now)

        babyCenter?.let { (bx, by) ->
            for (z in zones.filter { it.kind == "danger" }) {
                val inside = z.contains(bx, by)
                val was = zoneInside[z.id] ?: false
                val streak = if (inside != was) (zoneStreak[z.id] ?: 0) + 1 else 0
                zoneStreak[z.id] = streak
                if (streak >= (if (inside) 3 else 8)) {
                    zoneInside[z.id] = inside
                    zoneStreak[z.id] = 0
                    listener.onZone(z.id, z.name, z.kind, inside, 0.85)
                }
            }
        }

        // One box per adult: strongest first, dropping boxes that mostly sit inside one already kept.
        val adultBoxes = mutableListOf<RectF>()
        for ((box, _) in persons.filter { it.second >= 0.4f }.sortedByDescending { it.second }) {
            if (bb != null && BabyTracker.iou(box, bb) >= 0.3f) continue
            if (BABY_IS_TOY && cotZones.isNotEmpty() && inCot(box) && area(box) < 0.15f) continue  // the plush, not an adult
            if (adultBoxes.none { overlapOfSmaller(it, box) > 0.5f }) adultBoxes += box
        }
        val inDanger = babyCenter?.let { (bx, by) -> zones.firstOrNull { it.kind == "danger" && it.contains(bx, by) }?.name }
        overlayFlow.value = overlayFlow.value.copy(
            baby = bb?.let { RectF(it) }, adults = adultBoxes,
            hazards = hazards.map { (label, box, _) -> label to norm(box) },
            chest = if (bb != null && sleep.state == "asleep") chestRegion(bb) else null,
            faceCovered = coveredSent, dangerZoneHit = inDanger)

        val seen = hazards.map { it.first }.toSet()
        for (label in listOf("knife", "scissors")) {
            hazardStreak[label] = if (label in seen) (hazardStreak[label] ?: 0) + 1 else 0
        }
        for ((label, box, score) in hazards) {
            val center = babyCenter ?: continue
            if ((hazardStreak[label] ?: 0) < 2 || now - (lastHazardAt[label] ?: 0L) < 60_000) continue
            lastHazardAt[label] = now
            val dist = hypot(box.centerX() / w - center.first, box.centerY() / h - center.second).coerceIn(0.0, 1.0)
            listener.onHazard(label, dist, score.toDouble())
        }
    }

    private fun analyzeFaces(bmp: Bitmap, now: Long) {
        val all = faces!!.analyze(bmp)
        val bb = babyBox
        fun area(r: RectF) = r.width() * r.height()
        val babyFace = if (bb != null) {
            val grown = RectF(bb.left - 0.05f, bb.top - 0.05f, bb.right + 0.05f, bb.bottom + 0.05f)
            all.filter { grown.contains(it.box.centerX(), it.box.centerY()) }.maxByOrNull { area(it.box) }
        } else if (all.size == 1 && !adultPresent) all.first() else null
        babyFace?.let { f ->
            lastBabyFaceAt = now
            sleep.onEyes(f.eyesClosed > 0.5, now)
            faceSignMax = maxOf(faceSignMax, FaceAnalyzer.faceSign(f.grimace))
            if (f.smile > 0.6 && f.eyesClosed < 0.4 && now - lastSmileAt > 10 * 60_000) {
                lastSmileAt = now
                listener.onBody("smile", f.smile.coerceIn(0.0, 1.0))
            }
        }
        val adults = all.filter { it !== babyFace }
        val k = known ?: return
        enrollName?.let { name ->
            val face = adults.maxByOrNull { area(it.box) } ?: all.maxByOrNull { area(it.box) } ?: return
            k.embed(bmp, face.box)?.let { e ->
                k.add(name, e)
                enrollCount++
                listener.onEnrolled(name, enrollCount)
                if (enrollCount >= ENROL_SAMPLES) enrollName = null
            }
            return
        }
        if (k.isEmpty || adults.isEmpty()) { unknownStreak = 0; return }
        val worst = adults.mapNotNull { f -> k.embed(bmp, f.box)?.let { k.bestMatch(it)?.second ?: 0.0 } }.minOrNull() ?: return
        unknownStreak = if (worst < UNKNOWN_BELOW) unknownStreak + 1 else 0
        if (unknownStreak >= 3 && now - lastUnknownAt > 10 * 60_000) {
            lastUnknownAt = now
            listener.onUnknownAdult(worst)
        }
    }

    /** Out of view / back, out of the cot / back, baby alone / adult back, face covered / visible. */
    private fun updatePresence(now: Long) {
        if (tracker.confirmed) everSeen = true
        val lost = tracker.isLost(now)
        if (everSeen && lost && !blocked && !outOfViewSent) {
            outOfViewSent = true
            listener.onPresence("out_of_view", 0.8)
        } else if (outOfViewSent && babyVisible) {
            outOfViewSent = false
            listener.onPresence("back_in_view", 0.85)
        }

        val cots = zones.filter { it.kind == "cot" }
        val c = babyCenter
        if (cots.isNotEmpty() && c != null && babyVisible) {
            val inside = cots.any { it.contains(c.first, c.second) }
            if (inside) { outsideCotSince = 0; if (insideCotSince == 0L) insideCotSince = now }
            else { insideCotSince = 0; if (outsideCotSince == 0L) outsideCotSince = now }
            if (!outOfCotSent && !inside && now - outsideCotSince > 5_000) {
                outOfCotSent = true
                listener.onPresence("out_of_cot", 0.8)
            } else if (outOfCotSent && inside && now - insideCotSince > 3_000) {
                outOfCotSent = false
                listener.onPresence("in_cot", 0.85)
            }
        }

        val awake = sleep.state == "awake" || sleep.state == "unknown"
        if (adultPresent) {
            aloneSince = 0
            if (adultSince == 0L) adultSince = now
            if (aloneSent && now - adultSince > 3_000) {
                aloneSent = false
                listener.onPresence("adult_returned", 0.85)
            }
        } else {
            adultSince = 0
            if (babyVisible && awake) {
                if (aloneSince == 0L) aloneSince = now
                if (!aloneSent && now - aloneSince >= aloneMinutes * 60_000) {
                    aloneSent = true
                    listener.onPresence("baby_alone", 0.8, (now - aloneSince) / 1000.0)
                }
            } else if (!babyVisible || !awake) aloneSince = 0
        }

        // Face covered: asleep, the face was seen in the last 3 min but not for 30 s, and very still.
        if (faces != null && sleep.state == "asleep" && babyVisible && lastBabyFaceAt > 0) {
            val unseen = now - lastBabyFaceAt
            if (!coveredSent && unseen in 30_000..180_000 && recentMotion < 0.03) {
                coveredSent = true
                listener.onBody("face_covered", 0.6)
            }
        }
        if (coveredSent && now - lastBabyFaceAt < 2_000) {
            coveredSent = false
            listener.onBody("face_visible", 0.9)
        }
    }

    private fun trackBreathing(frame: Frame, motion: Double, now: Long) {
        val bb = babyBox
        if (sleep.state != "asleep" || bb == null || motion > 0.05) {
            breathing.reset()
            breathingRpm = null
            return
        }
        breathing.sample(frame, uprightToSensor(chestRegion(bb), frame.rotation), now)
        if (now - lastBreathEval < 5_000) return
        lastBreathEval = now
        val (rpm, q) = breathing.estimate() ?: return
        if (q < 0.45) { breathingRpm = null; return }
        breathingRpm = rpm
        listener.onBreathing(rpm, q)
        irregularStreak = if ((rpm < 20 || rpm > 70) && q > 0.6) irregularStreak + 1 else 0
        if (irregularStreak >= 6 && now - lastIrregularAt > 10 * 60_000) {
            lastIrregularAt = now
            listener.onBody("breathing_irregular", 0.6, rpm)
        }
    }

    private fun upright(bmp: Bitmap, rotation: Int): Bitmap {
        if (rotation == 0) return bmp
        val m = Matrix().apply { postRotate(rotation.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    /** 32x24 grid of average brightness from the Y plane, plus mean and standard deviation. */
    private fun lumaGrid(frame: Frame): Triple<IntArray, Double, Double> {
        val plane = frame.plane(0)
        val buf = plane.buffer
        val gw = 32
        val gh = 24
        val grid = IntArray(gw * gh)
        var sum = 0.0
        var sumSq = 0.0
        for (gy in 0 until gh) {
            val y = gy * frame.height / gh + frame.height / gh / 2
            for (gx in 0 until gw) {
                val x = gx * frame.width / gw + frame.width / gw / 2
                val idx = y * plane.rowStride + x * plane.pixelStride
                val v = if (idx < buf.limit()) buf.get(idx).toInt() and 0xFF else 0
                grid[gy * gw + gx] = v
                sum += v
                sumSq += v * v
            }
        }
        val n = grid.size.toDouble()
        val mean = sum / n
        return Triple(grid, mean, sqrt((sumSq / n - mean * mean).coerceAtLeast(0.0)))
    }

    companion object {
        /** The latest overlay (one vision pipeline per process). */
        internal val overlayFlow = MutableStateFlow(Overlay())
        val overlay: StateFlow<Overlay> = overlayFlow

        private const val TAG = "NoemaVision"
        const val MODEL = "efficientdet_lite0.tflite"
        private const val DETECT_EVERY_MS = 250L
        private const val FACE_EVERY_MS = 330L
        private const val ENROL_SAMPLES = 5
        private const val UNKNOWN_BELOW = 0.55

        fun videosDir(context: Context): File =
            File(context.getExternalFilesDir(null), "videos").also { it.mkdirs() }

        fun listVideos(context: Context): List<String> =
            videosDir(context).listFiles { f -> f.isFile && f.extension.lowercase() in setOf("mp4", "mkv", "webm", "3gp") }
                ?.map { it.name }?.sorted() ?: emptyList()
    }
}

/** Intersection area over the smaller box's area (1 = one box lies inside the other). */
internal fun overlapOfSmaller(a: RectF, b: RectF): Float {
    val w = minOf(a.right, b.right) - maxOf(a.left, b.left)
    val h = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
    if (w <= 0f || h <= 0f) return 0f
    val smaller = minOf(a.width() * a.height(), b.width() * b.height())
    return if (smaller <= 0f) 0f else w * h / smaller
}
