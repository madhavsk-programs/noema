package app.noema.room.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Faces in the frame, from MediaPipe Face Landmarker (478 landmarks + 52 expression scores):
 * where each face is, whether the eyes are closed, a grimace level (brow down, eyes squeezed,
 * nose wrinkled, mouth stretched: the face signs used in infant pain scales such as FLACC/NIPS)
 * and a smile level. Note: the model is trained on adults; infant faces work less reliably.
 */
class FaceAnalyzer(context: Context) {

    data class Face(val box: RectF, val eyesClosed: Double, val grimace: Double, val smile: Double)

    private val landmarker = FaceLandmarker.createFromOptions(
        context,
        FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
            .setRunningMode(RunningMode.IMAGE)
            .setNumFaces(3)
            .setMinFaceDetectionConfidence(0.4f)
            .setOutputFaceBlendshapes(true)
            .build(),
    )

    fun analyze(bitmap: Bitmap): List<Face> {
        val result = landmarker.detect(BitmapImageBuilder(bitmap).build())
        val shapes = result.faceBlendshapes().orElse(emptyList())
        return result.faceLandmarks().mapIndexed { i, lms ->
            var l = 1f; var t = 1f; var r = 0f; var b = 0f
            for (p in lms) { l = min(l, p.x()); t = min(t, p.y()); r = max(r, p.x()); b = max(b, p.y()) }
            val s = shapes.getOrNull(i)?.associate { it.categoryName() to it.score().toDouble() } ?: emptyMap()
            fun avg(a: String, b2: String) = ((s[a] ?: 0.0) + (s[b2] ?: 0.0)) / 2
            val grimace = 0.35 * avg("browDownLeft", "browDownRight") + 0.30 * avg("eyeSquintLeft", "eyeSquintRight") +
                0.20 * avg("noseSneerLeft", "noseSneerRight") + 0.15 * avg("mouthStretchLeft", "mouthStretchRight")
            Face(RectF(l, t, r, b), avg("eyeBlinkLeft", "eyeBlinkRight"), grimace, avg("mouthSmileLeft", "mouthSmileRight"))
        }
    }

    fun close() = landmarker.close()

    companion object {
        const val MODEL = "face_landmarker.task"

        /** Grimace level as a FLACC-style face sign: 0 relaxed, 1 occasional grimace, 2 strong. */
        fun faceSign(grimace: Double): Int = when {
            grimace >= 0.35 -> 2
            grimace >= 0.18 -> 1
            else -> 0
        }
    }
}

/**
 * Registered caregivers (parents, grandparents, nanny), recognised on this phone only.
 * Each is a few face "embeddings" (MediaPipe Image Embedder) saved in app storage; nothing
 * leaves the phone. Demo-grade: a general image embedder, not a dedicated face-ID model.
 */
class KnownPeople(context: Context, private val file: File) {

    private val embedder = ImageEmbedder.createFromOptions(
        context,
        ImageEmbedder.ImageEmbedderOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
            .setRunningMode(RunningMode.IMAGE)
            .setL2Normalize(true)
            .build(),
    )
    private val people = LinkedHashMap<String, MutableList<FloatArray>>()

    init { load() }

    val names: List<String> get() = synchronized(people) { people.keys.toList() }
    val isEmpty: Boolean get() = synchronized(people) { people.isEmpty() }

    /** Embedding of a face crop (box in normalised coordinates, with a margin). */
    fun embed(bitmap: Bitmap, box: RectF): FloatArray? {
        val m = 0.2f * box.width()
        val l = ((box.left - m) * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val t = ((box.top - m) * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        val r = ((box.right + m) * bitmap.width).toInt().coerceIn(l + 1, bitmap.width)
        val b = ((box.bottom + m) * bitmap.height).toInt().coerceIn(t + 1, bitmap.height)
        if (r - l < 24 || b - t < 24) return null // too small to tell anyone apart
        val crop = Bitmap.createBitmap(bitmap, l, t, r - l, b - t)
        val res = embedder.embed(BitmapImageBuilder(crop).build())
        return res.embeddingResult().embeddings().firstOrNull()?.floatEmbedding()
    }

    /** Best match as (name, similarity 0..1). */
    fun bestMatch(e: FloatArray): Pair<String, Double>? = synchronized(people) {
        people.flatMap { (name, list) -> list.map { name to dot(e, it) } }.maxByOrNull { it.second }
    }

    fun add(name: String, e: FloatArray) = synchronized(people) {
        people.getOrPut(name) { mutableListOf() }.add(e)
        save()
    }

    fun remove(name: String) = synchronized(people) {
        people.remove(name)
        save()
    }

    private fun dot(a: FloatArray, b: FloatArray): Double {
        var s = 0.0
        for (i in 0 until min(a.size, b.size)) s += a[i] * b[i]
        return s
    }

    private fun save() {
        val json = JSONObject()
        people.forEach { (n, list) -> json.put(n, JSONArray(list.map { JSONArray(it.toList()) })) }
        file.writeText(json.toString())
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val json = JSONObject(file.readText())
            json.keys().forEach { n ->
                val arr = json.getJSONArray(n)
                people[n] = (0 until arr.length()).map { i ->
                    val v = arr.getJSONArray(i)
                    FloatArray(v.length()) { v.getDouble(it).toFloat() }
                }.toMutableList()
            }
        }
    }

    fun close() = embedder.close()

    companion object {
        const val MODEL = "mobilenet_v3_small.tflite"
    }
}
