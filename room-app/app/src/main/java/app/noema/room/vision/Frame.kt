package app.noema.room.vision

import android.graphics.Bitmap
import android.media.Image
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer

/** One plane of a YUV 4:2:0 frame. */
class PlaneData(val buffer: ByteBuffer, val rowStride: Int, val pixelStride: Int)

/**
 * A camera or video-file frame in YUV 4:2:0, shared by the AI, the Rewind recorder and live video.
 * Only valid until the producer releases it (do not keep it after the callback returns).
 */
interface Frame {
    val width: Int
    val height: Int
    /** Clockwise rotation needed to show the frame upright. */
    val rotation: Int
    val timestampNs: Long
    fun plane(i: Int): PlaneData
    fun toBitmap(): Bitmap
}

class CameraFrame(private val image: ImageProxy) : Frame {
    override val width get() = image.width
    override val height get() = image.height
    override val rotation get() = image.imageInfo.rotationDegrees
    override val timestampNs: Long = System.nanoTime()
    override fun plane(i: Int) = image.planes[i].let { PlaneData(it.buffer, it.rowStride, it.pixelStride) }
    override fun toBitmap(): Bitmap = image.toBitmap()
}

/** A decoded video-file frame (MediaCodec output image). */
class ImageFrame(private val image: Image, override val rotation: Int) : Frame {
    override val width get() = image.width
    override val height get() = image.height
    override val timestampNs: Long = System.nanoTime()
    override fun plane(i: Int) = image.planes[i].let { PlaneData(it.buffer, it.rowStride, it.pixelStride) }
    override fun toBitmap(): Bitmap = yuvToBitmap(this)
}

/** Plain YUV 4:2:0 -> ARGB conversion (BT.601), used for video-file frames. */
fun yuvToBitmap(f: Frame): Bitmap {
    val w = f.width
    val h = f.height
    val y = f.plane(0)
    val u = f.plane(1)
    val v = f.plane(2)
    val out = IntArray(w * h)
    for (row in 0 until h) {
        val yRow = row * y.rowStride
        val uvRow = (row / 2)
        for (col in 0 until w) {
            val yy = (y.buffer.get(yRow + col * y.pixelStride).toInt() and 0xFF) - 16
            val uu = (u.buffer.get(uvRow * u.rowStride + (col / 2) * u.pixelStride).toInt() and 0xFF) - 128
            val vv = (v.buffer.get(uvRow * v.rowStride + (col / 2) * v.pixelStride).toInt() and 0xFF) - 128
            val c = 1.164f * yy
            val r = (c + 1.596f * vv).toInt().coerceIn(0, 255)
            val g = (c - 0.392f * uu - 0.813f * vv).toInt().coerceIn(0, 255)
            val b = (c + 2.017f * uu).toInt().coerceIn(0, 255)
            out[row * w + col] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
}

/** Copies one plane into a tightly packed or strided destination (used by live video and the recorder). */
fun copyPlane(src: PlaneData, dst: ByteBuffer, dstRowStride: Int, dstPixelStride: Int, w: Int, h: Int) {
    val s = src.buffer
    for (row in 0 until h) {
        val sBase = row * src.rowStride
        val dBase = row * dstRowStride
        if (src.pixelStride == 1 && dstPixelStride == 1) {
            val len = minOf(w, s.limit() - sBase).coerceAtLeast(0)
            for (col in 0 until len) dst.put(dBase + col, s.get(sBase + col))
        } else {
            for (col in 0 until w) {
                val si = sBase + col * src.pixelStride
                if (si < s.limit()) dst.put(dBase + col * dstPixelStride, s.get(si))
            }
        }
    }
}
