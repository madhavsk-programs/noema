package app.noema.family.data

import org.json.JSONObject
import java.time.Instant
import java.util.UUID

/** Builders for the contract envelopes the family app sends (contract/README.md). */
object Envelopes {
    fun envelope(type: String, babyId: String, payload: JSONObject, deviceId: String? = null): JSONObject =
        JSONObject()
            .put("schema_version", "1.0")
            .put("id", UUID.randomUUID().toString())
            .put("type", type)
            .put("baby_id", babyId)
            .put("device_id", deviceId ?: JSONObject.NULL)
            .put("source", "family")
            .put("ts", Instant.now().toString())
            .put("payload", payload)

    fun command(babyId: String, payload: JSONObject, deviceId: String? = null) = envelope("command", babyId, payload, deviceId)

    fun alertUpdate(babyId: String, alertId: String, action: String) =
        envelope("alert_update", babyId, JSONObject().put("alert_id", alertId).put("action", action))

    fun signal(babyId: String, deviceId: String, sessionId: String, kind: String, sdp: String? = null,
               candidate: JSONObject? = null, talkBack: Boolean = false) =
        envelope("signal", babyId, JSONObject().put("session_id", sessionId).put("kind", kind).put("talk_back", talkBack).apply {
            sdp?.let { put("sdp", it) }
            candidate?.let { put("candidate", it) }
        }, deviceId)

    /** A care log (feed, diaper, sleep, medicine, activity...): payload without occurred_at gets "now". */
    fun careLog(babyId: String, payload: JSONObject): JSONObject {
        if (!payload.has("occurred_at")) payload.put("occurred_at", Instant.now().toString())
        return envelope("care_log", babyId, payload)
    }

    fun newId(prefix: String) = "$prefix-" + UUID.randomUUID().toString().substring(0, 8)
}
