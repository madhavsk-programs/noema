package app.noema.room.audio

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.ZipInputStream

/**
 * YAMNet sound classes (521 AudioSet labels) on the phone, with the TensorFlow Lite runtime.
 *
 * Why not MediaPipe's audio task: MediaPipe's audio and vision libraries each ship their own copy of the
 * MediaPipe native core, and an app can only use one of them; with both, the vision tasks crash at start
 * ("ObjectDetectorGraph not found"). Running YAMNet directly avoids the clash.
 */
class Yamnet(context: Context, asset: String) : AutoCloseable {
    private val model: MappedByteBuffer = context.assets.openFd(asset).use { fd ->
        FileInputStream(fd.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
    }
    private val interpreter = Interpreter(model, Interpreter.Options().setNumThreads(2))
    /** The label list is packed inside the .tflite file (TFLite metadata keeps it as an attached zip). */
    val labels: List<String> = context.assets.open(asset).use { stream ->
        ZipInputStream(stream).use { zip ->
            generateSequence { zip.nextEntry }.firstOrNull { it.name.endsWith(".txt") }
                ?.let { zip.readBytes().decodeToString().lines().filter { l -> l.isNotBlank() } } ?: emptyList()
        }
    }
    private val inputLength: Int = interpreter.getInputTensor(0).shape().fold(1) { a, b -> a * b }
    private val outShape: IntArray = interpreter.getOutputTensor(0).shape()
    private val input: ByteBuffer = ByteBuffer.allocateDirect(inputLength * 4).order(ByteOrder.nativeOrder())

    /** Scores per label for one window of 16 kHz mono samples (padded or cut to the model's length). */
    fun classify(samples: FloatArray): Map<String, Float> {
        input.rewind()
        for (i in 0 until inputLength) input.putFloat(if (i < samples.size) samples[i] else 0f)
        input.rewind()
        val frames = if (outShape.size == 2) outShape[0] else 1
        val classes = outShape.last()
        val out = Array(frames) { FloatArray(classes) }
        interpreter.run(input, out)
        val scores = HashMap<String, Float>(classes)
        for (c in 0 until classes) {
            var best = 0f
            for (f in 0 until frames) best = maxOf(best, out[f][c])
            scores[labels.getOrElse(c) { "class_$c" }] = best
        }
        return scores
    }

    override fun close() = interpreter.close()
}
