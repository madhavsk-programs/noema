package app.noema.room.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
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
    }

    fun interface FrameSink { fun onFrame(frame: Frame) }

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
                .setScoreThreshold(0.35f)
                .setMaxResults(10)
                .build(),
        )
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
                .build()
            analysis.setAnalyzer(executor) { image ->
                if (source == "camera") process(CameraFrame(image))
                image.close()
            }
            p.unbindAll()
            p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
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
            if (!blocked && now - darkSince > 3000) { blocked = true; listener.onCameraBlocked(true) }
        } else {
            darkSince = 0
            if (brightSince == 0L) brightSince = now
            if (blocked && now - brightSince > 2000) { blocked = false; listener.onCameraBlocked(false) }
        }
    }

    private fun detect(frame: Frame, now: Long) {
        val det = detector ?: return
        val bmp = upright(frame.toBitmap(), frame.rotation)
        lastBitmap = bmp
        val result = det.detect(BitmapImageBuilder(bmp).build())
        val w = bmp.width.toDouble()
        val h = bmp.height.toDouble()
        val persons = ArrayList<RectF>()
        val dolls = ArrayList<RectF>()
        val hazards = ArrayList<Triple<String, RectF, Float>>()
        for (d in result.detections()) {
            val cat = d.categories().firstOrNull() ?: continue
            when (cat.categoryName()) {
                "person" -> persons += d.boundingBox()
                "teddy bear" -> dolls += d.boundingBox()
                "knife", "scissors" -> if (cat.score() >= 0.45f) hazards += Triple(cat.categoryName(), d.boundingBox(), cat.score())
            }
        }
        // The baby: a doll/teddy if seen, otherwise the smallest person in view.
        val baby = dolls.maxByOrNull { it.width() * it.height() } ?: persons.minByOrNull { it.width() * it.height() }
        babyVisible = baby != null
        adultPresent = persons.size >= 2 || (persons.isNotEmpty() && dolls.isNotEmpty())
        babyCenter = baby?.let { it.centerX() / w to it.centerY() / h }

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
        private const val TAG = "NoemaVision"
        const val MODEL = "efficientdet_lite0.tflite"
        private const val DETECT_EVERY_MS = 250L

        fun videosDir(context: Context): File =
            File(context.getExternalFilesDir(null), "videos").also { it.mkdirs() }

        fun listVideos(context: Context): List<String> =
            videosDir(context).listFiles { f -> f.isFile && f.extension.lowercase() in setOf("mp4", "mkv", "webm", "3gp") }
                ?.map { it.name }?.sorted() ?: emptyList()
    }
}
