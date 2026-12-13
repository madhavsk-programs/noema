package app.noema.room.net

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Builds NOEMA contract v1 envelopes (see contract/README.md) as JSON.
 * The room phone sends: reading, detection, heartbeat, signal.
 */
class Envelopes(private val babyId: String, private val deviceId: String) {

    fun envelope(type: String, payload: JSONObject, ts: Instant = Instant.now()): JSONObject =
        JSONObject()
            .put("schema_version", "1.0")
            .put("id", UUID.randomUUID().toString())
            .put("type", type)
            .put("baby_id", babyId)
            .put("device_id", deviceId)
            .put("source", "room")
            .put("ts", iso(ts))
            .put("payload", payload)

    fun detection(kind: String, confidence: Double, fields: Map<String, Any?> = emptyMap()): JSONObject {
        val p = JSONObject().put("kind", kind).put("confidence", confidence.coerceIn(0.0, 1.0))
        fields.forEach { (k, v) -> if (v != null) p.put(k, v) }
        return envelope("detection", p)
    }

    fun signal(sessionId: String, kind: String, sdp: String? = null, candidate: JSONObject? = null): JSONObject {
        val p = JSONObject().put("session_id", sessionId).put("kind", kind)
        if (sdp != null) p.put("sdp", sdp)
        if (candidate != null) p.put("candidate", candidate)
        return envelope("signal", p)
    }

    companion object {
        private val FMT: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(ZoneOffset.UTC)
        fun iso(t: Instant): String = FMT.format(t)
    }
}
