package app.noema.room.rewind

import android.graphics.Bitmap
import android.util.Log
import app.noema.room.net.BackendClient
import app.noema.room.net.Envelopes
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * The only path by which pictures or video leave the room phone, and only as the parents allow:
 *  - snapshots: one small JPEG per important event      (settings.snapshots)
 *  - event clips: the Rewind minute containing an urgent event (settings.event_clips)
 *  - Rewind minutes: when a family member asks for a moment (rewind_request)
 */
class MediaUploader(private val backend: BackendClient, private val recorder: RewindRecorder) {

    @Volatile var snapshotsEnabled = true
    @Volatile var eventClipsEnabled = false

    /** Bytes of video uploaded since start (privacy view). */
    val videoBytesUploaded = AtomicLong(0)
    val imageBytesUploaded = AtomicLong(0)

    private val worker = Executors.newSingleThreadExecutor()
    private val pendingEventClips = CopyOnWriteArrayList<Pair<String, Instant>>()

    /** Uploads a snapshot for [eventId] (if allowed) and returns its clip id for the detection's snapshot_id. */
    fun snapshot(bitmap: Bitmap?, eventId: String?): String? {
        if (!snapshotsEnabled || bitmap == null) return null
        val clipId = UUID.randomUUID().toString()
        val jpeg = ByteArrayOutputStream().use { out ->
            val scaled = if (bitmap.width > 640) Bitmap.createScaledBitmap(bitmap, 640, bitmap.height * 640 / bitmap.width, true) else bitmap
            scaled.compress(Bitmap.CompressFormat.JPEG, 60, out)
            out.toByteArray()
        }
        val meta = meta(clipId, "snapshot", Instant.now(), 0.0).apply { eventId?.let { put("event_id", it) } }
        upload(meta, "image/jpeg", bytes = jpeg) { imageBytesUploaded.addAndGet(jpeg.size.toLong()) }
        return clipId
    }

    /** A smile or first moment for Memories (follows the snapshots setting). */
    fun memory(bitmap: Bitmap?, eventId: String?) {
        if (!snapshotsEnabled || bitmap == null) return
        val jpeg = ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out); out.toByteArray() }
        val meta = meta(UUID.randomUUID().toString(), "memory", Instant.now(), 0.0).apply { eventId?.let { put("event_id", it) } }
        upload(meta, "image/jpeg", bytes = jpeg) { imageBytesUploaded.addAndGet(jpeg.size.toLong()) }
    }

    /** Remember an urgent event; its minute is uploaded once that minute's file is closed. */
    fun eventClip(eventId: String, at: Instant = Instant.now()) {
        if (eventClipsEnabled && recorder.keepHours > 0) pendingEventClips += eventId to at
    }

    /** Called by the recorder when a 1-minute file is finished. */
    fun onSegmentClosed(seg: RewindRecorder.Segment) {
        for (item in pendingEventClips) {
            val (eventId, at) = item
            if (!at.isBefore(seg.start) && at.isBefore(seg.end.plusSeconds(1))) {
                pendingEventClips.remove(item)
                uploadSegment(seg, "event") { put("event_id", eventId) }
            } else if (at.isBefore(Instant.now().minusSeconds(300))) {
                pendingEventClips.remove(item) // its minute is gone or was not recorded
            }
        }
    }

    /** A family member asked to see [from, to] (max 10 minutes). */
    fun rewindRequest(requestId: String, from: Instant, to: Instant) = worker.execute {
        val end = minOf(to, from.plusSeconds(600))
        val segs = recorder.segmentsBetween(from, end)
        if (segs.isEmpty()) Log.i(TAG, "rewind $requestId: nothing recorded between $from and $end")
        segs.forEach { seg -> uploadSegmentNow(seg, "rewind") { put("request_id", requestId) } }
    }

    private fun uploadSegment(seg: RewindRecorder.Segment, kind: String, extra: JSONObject.() -> Unit) =
        worker.execute { uploadSegmentNow(seg, kind, extra) }

    private fun uploadSegmentNow(seg: RewindRecorder.Segment, kind: String, extra: JSONObject.() -> Unit) {
        if (!seg.file.exists()) return
        val meta = meta(UUID.randomUUID().toString(), kind, seg.start, seg.durationS).apply(extra)
        val size = seg.file.length()
        if (retrying { backend.uploadClip(meta, "video/mp4", file = seg.file) }) videoBytesUploaded.addAndGet(size)
    }

    private fun upload(meta: JSONObject, type: String, bytes: ByteArray, onDone: () -> Unit) = worker.execute {
        if (retrying { backend.uploadClip(meta, type, bytes = bytes) }) onDone()
    }

    private fun retrying(block: () -> Boolean): Boolean {
        repeat(3) { attempt ->
            if (block()) return true
            Thread.sleep(2000L * (attempt + 1))
        }
        return false
    }

    private fun meta(clipId: String, kind: String, start: Instant, durationS: Double) = JSONObject()
        .put("clip_id", clipId).put("kind", kind).put("start", Envelopes.iso(start)).put("duration_s", durationS)

    fun stop() = worker.shutdown()

    companion object {
        private const val TAG = "NoemaUpload"
    }
}
