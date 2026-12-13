package app.noema.room.rewind

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Bundle
import android.util.Log
import app.noema.room.vision.Frame
import app.noema.room.vision.VisionPipeline
import app.noema.room.vision.copyPlane
import java.io.File
import java.time.Instant
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Rewind: a dashcam-style loop recording kept only on this phone.
 *
 * Video (H.264, ~480p, 10 fps, ~700 kbps) and sound (AAC, 16 kHz mono) are encoded on the phone
 * into 1-minute MP4 files named `<startEpochSeconds>_<durationMs>.mp4`. Files older than
 * [keepHours] are deleted. Nothing is uploaded unless a family member asks for a moment
 * (rewind_request) or the parents turned on event clips.
 */
class RewindRecorder(
    private val dir: File,
    @Volatile var keepHours: Double,
    private val onSegmentClosed: (Segment) -> Unit,
) : VisionPipeline.FrameSink {

    data class Segment(val start: Instant, val file: File, val durationS: Double) {
        val end: Instant get() = start.plusMillis((durationS * 1000).toLong())
    }

    private val lock = Any()
    private val t0 = System.nanoTime()
    private val callbacks = Executors.newSingleThreadExecutor()

    private var video: MediaCodec? = null
    private var audio: MediaCodec? = null
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var width = 0
    private var height = 0
    private var rotation = 0
    private var lastFrameNs = 0L
    private var videoStartedNs = 0L

    private var muxer: MediaMuxer? = null
    private var muxVideo = -1
    private var muxAudio = -1
    private var segStart: Instant? = null
    private var segFile: File? = null
    private var segBaseUs = 0L
    private var lastVideoUs = 0L
    @Volatile private var cutRequested = false
    private var cutMinute = -1L
    @Volatile private var running = true
    private var videoDrain: Thread? = null
    private var audioDrain: Thread? = null

    init {
        dir.mkdirs()
        dir.listFiles { f -> f.name.endsWith(".partial.mp4") }?.forEach { it.delete() } // left by a crash
    }

    val isRecording: Boolean get() = muxer != null

    // ------------------------------------------------------------------ video in

    override fun onFrame(frame: Frame) {
        if (!running) return
        if (keepHours <= 0) {
            if (muxer != null) synchronized(lock) { closeSegment() }
            return
        }
        val now = System.nanoTime()
        if (now - lastFrameNs < FRAME_INTERVAL_NS) return
        lastFrameNs = now
        synchronized(lock) {
            if (video == null || frame.width != width || frame.height != height || frame.rotation != rotation) {
                restartVideo(frame.width, frame.height, frame.rotation)
            }
            maybeRequestCut()
        }
        val codec = video ?: return
        val idx = runCatching { codec.dequeueInputBuffer(0) }.getOrDefault(-1)
        if (idx < 0) return // encoder busy: drop this frame
        val image = codec.getInputImage(idx) ?: return
        for (i in 0..2) {
            val p = image.planes[i]
            val w = if (i == 0) width else (width + 1) / 2
            val h = if (i == 0) height else (height + 1) / 2
            copyPlane(frame.plane(i), p.buffer, p.rowStride, p.pixelStride, w, h)
        }
        codec.queueInputBuffer(idx, 0, width * height * 3 / 2, ptsUs(now), 0)
    }

    private fun restartVideo(w: Int, h: Int, rot: Int) {
        closeSegment()
        video?.let { runCatching { it.stop(); it.release() } }
        videoDrain?.interrupt()
        width = w; height = h; rotation = rot
        videoFormat = null
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 700_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        video = codec
        videoStartedNs = System.nanoTime()
        videoDrain = Thread({ drain(codec, isVideo = true) }, "noema-rewind-video").apply { start() }
    }

    /** At each new wall-clock minute, ask for a key frame and cut the file there. */
    private fun maybeRequestCut() {
        val start = segStart ?: return
        val minute = Instant.now().epochSecond / 60
        if (minute > start.epochSecond / 60 && cutMinute != minute) {
            cutMinute = minute
            requestCut()
        }
    }

    private fun requestCut() {
        cutRequested = true
        runCatching { video?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    // ------------------------------------------------------------------ audio in

    /** PCM from the sound watcher (16 kHz mono float). Called on the sound thread. */
    fun onAudio(samples: FloatArray) {
        if (!running || keepHours <= 0) return
        val codec = audio ?: synchronized(lock) { audio ?: startAudio() } ?: return
        val idx = runCatching { codec.dequeueInputBuffer(5_000) }.getOrDefault(-1)
        if (idx < 0) return
        val buf = codec.getInputBuffer(idx) ?: return
        buf.clear()
        val n = minOf(samples.size, buf.capacity() / 2)
        for (i in 0 until n) buf.putShort((samples[i].coerceIn(-1f, 1f) * 32767).toInt().toShort())
        val durUs = n * 1_000_000L / AUDIO_RATE
        codec.queueInputBuffer(idx, 0, n * 2, (ptsUs(System.nanoTime()) - durUs).coerceAtLeast(0), 0)
    }

    private fun startAudio(): MediaCodec? = runCatching {
        val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AUDIO_RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { c ->
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            audio = c
            audioDrain = Thread({ drain(c, isVideo = false) }, "noema-rewind-audio").apply { start() }
        }
    }.onFailure { Log.w(TAG, "audio encoder unavailable", it) }.getOrNull()

    // ------------------------------------------------------------------ encoder output -> files

    private fun drain(codec: MediaCodec, isVideo: Boolean) {
        val info = MediaCodec.BufferInfo()
        while (running && !Thread.currentThread().isInterrupted) {
            val idx = try { codec.dequeueOutputBuffer(info, 20_000) } catch (_: IllegalStateException) { return }
            when {
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> synchronized(lock) {
                    if (isVideo) videoFormat = codec.outputFormat else audioFormat = codec.outputFormat
                }
                idx >= 0 -> {
                    val data = codec.getOutputBuffer(idx)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (data != null && info.size > 0 && !config) {
                        synchronized(lock) { if (isVideo) writeVideo(data, info) else writeAudio(data, info) }
                    }
                    runCatching { codec.releaseOutputBuffer(idx, false) }
                }
            }
        }
    }

    private fun writeVideo(data: java.nio.ByteBuffer, info: MediaCodec.BufferInfo) {
        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        if (key && (muxer == null || cutRequested)) {
            if (muxer != null) closeSegment()
            cutRequested = false
            openSegment(info.presentationTimeUs)
        }
        val m = muxer ?: return
        val out = MediaCodec.BufferInfo().apply {
            set(info.offset, info.size, info.presentationTimeUs - segBaseUs, info.flags)
        }
        runCatching { m.writeSampleData(muxVideo, data, out) }.onFailure { Log.w(TAG, "video write", it) }
        lastVideoUs = info.presentationTimeUs
    }

    private fun writeAudio(data: java.nio.ByteBuffer, info: MediaCodec.BufferInfo) {
        val m = muxer ?: return
        if (muxAudio < 0 || info.presentationTimeUs < segBaseUs) return
        val out = MediaCodec.BufferInfo().apply {
            set(info.offset, info.size, info.presentationTimeUs - segBaseUs, info.flags)
        }
        runCatching { m.writeSampleData(muxAudio, data, out) }
    }

    private fun openSegment(baseUs: Long) {
        val vf = videoFormat ?: return
        // Wait briefly for the audio format so most files have sound; never block video for long.
        val af = audioFormat
        if (af == null && audio != null && System.nanoTime() - videoStartedNs < 3_000_000_000L) return
        val start = Instant.now()
        val file = File(dir, "${start.epochSecond}.partial.mp4")
        val m = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        m.setOrientationHint(rotation)
        muxVideo = m.addTrack(vf)
        muxAudio = af?.let { m.addTrack(it) } ?: -1
        m.start()
        muxer = m
        segStart = start
        segFile = file
        segBaseUs = baseUs
        lastVideoUs = baseUs
    }

    private fun closeSegment() {
        val m = muxer ?: return
        val start = segStart!!
        val file = segFile!!
        muxer = null
        segStart = null
        val durationS = (lastVideoUs - segBaseUs) / 1_000_000.0 + 1.0 / FPS
        val ok = runCatching { m.stop() }.isSuccess
        runCatching { m.release() }
        if (!ok || durationS < 0.5) {
            file.delete()
            return
        }
        val final = File(dir, "${start.epochSecond}_${(durationS * 1000).roundToInt()}.mp4")
        file.renameTo(final)
        val seg = Segment(start, final, durationS)
        callbacks.execute {
            prune()
            runCatching { onSegmentClosed(seg) }.onFailure { Log.w(TAG, "segment callback", it) }
        }
    }

    // ------------------------------------------------------------------ queries

    fun segments(): List<Segment> = (dir.listFiles { f -> NAME.matches(f.name) } ?: emptyArray())
        .mapNotNull { f ->
            NAME.matchEntire(f.name)?.let { m ->
                Segment(Instant.ofEpochSecond(m.groupValues[1].toLong()), f, m.groupValues[2].toLong() / 1000.0)
            }
        }
        .sortedBy { it.start }

    /** Segments overlapping [from, to]. If the minute being recorded is needed, it is closed first. */
    fun segmentsBetween(from: Instant, to: Instant): List<Segment> {
        val current = synchronized(lock) { segStart }
        if (current != null && current.isBefore(to)) {
            requestCut()
            val deadline = System.currentTimeMillis() + 6000
            while (synchronized(lock) { segStart } == current && System.currentTimeMillis() < deadline) Thread.sleep(100)
        }
        return segments().filter { it.start.isBefore(to) && it.end.isAfter(from) }
    }

    fun oldestStart(): Instant? = segments().firstOrNull()?.start

    fun minutesAvailable(): Double = segments().sumOf { it.durationS } / 60.0

    fun prune() {
        val cutoff = Instant.now().minusSeconds((keepHours * 3600).toLong())
        segments().filter { it.start.isBefore(cutoff) }.forEach { it.file.delete() }
    }

    fun stop() {
        running = false
        synchronized(lock) { closeSegment() }
        listOfNotNull(video, audio).forEach { runCatching { it.stop(); it.release() } }
        video = null
        audio = null
        callbacks.shutdown()
    }

    private fun ptsUs(nowNs: Long) = (nowNs - t0) / 1000

    companion object {
        private const val TAG = "NoemaRewind"
        private const val FPS = 10
        private const val FRAME_INTERVAL_NS = 1_000_000_000L / FPS
        private const val AUDIO_RATE = 16_000
        private val NAME = Regex("""(\d+)_(\d+)\.mp4""")
    }
}
