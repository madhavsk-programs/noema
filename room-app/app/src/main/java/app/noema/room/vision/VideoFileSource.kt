package app.noema.room.vision

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File

/**
 * Plays a recorded video file (e.g. an infant clip for the demo) as if it were the camera:
 * decodes it in real time, loops it, and hands each frame to [onFrame].
 * Files live in the app's external files folder `videos/` (copy them with adb push).
 */
class VideoFileSource(private val file: File, private val onFrame: (Frame) -> Unit) {
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        running = true
        thread = Thread({ runCatching { loop() }.onFailure { Log.w(TAG, "video file failed: ${file.name}", it) } },
            "noema-file-source").apply { start() }
    }

    fun stop() {
        running = false
        thread?.join(1500)
    }

    private fun loop() {
        while (running) playOnce()
    }

    private fun playOnce() {
        val extractor = MediaExtractor().apply { setDataSource(file.absolutePath) }
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: run { extractor.release(); running = false; return }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        val startNs = System.nanoTime()
        var inputDone = false
        try {
            while (running) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                if (outIdx >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        codec.releaseOutputBuffer(outIdx, false)
                        break
                    }
                    // pace to real time
                    val due = startNs + info.presentationTimeUs * 1000
                    val wait = (due - System.nanoTime()) / 1_000_000
                    if (wait > 0) Thread.sleep(wait)
                    codec.getOutputImage(outIdx)?.use { image -> onFrame(ImageFrame(image, rotation)) }
                    codec.releaseOutputBuffer(outIdx, false)
                }
            }
        } finally {
            codec.stop()
            codec.release()
            extractor.release()
        }
    }

    companion object {
        private const val TAG = "NoemaFileSource"
    }
}
