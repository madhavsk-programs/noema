package app.noema.room.net

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Keeps one WebSocket open to the backend (/ws/device), reconnecting with back-off.
 * Readings, detections and heartbeats go through the [Outbox] (saved until acknowledged);
 * live-video signals are sent directly and dropped when offline.
 */
class BackendClient(
    private val serverUrl: String,
    private val deviceToken: String,
    private val outbox: Outbox,
    private val onMessage: (JSONObject) -> Unit,
    private val onConnectionChange: (Boolean) -> Unit,
) {
    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var connected = false
    @Volatile private var stopped = false
    private var backoffSeconds = 1L

    /** Bytes of event data sent since start (shown in the privacy view). */
    val bytesSent = AtomicLong(0)

    val isConnected: Boolean get() = connected

    fun start() {
        stopped = false
        connect()
        scheduler.scheduleWithFixedDelay({ runCatching { flush() } }, 5, 5, TimeUnit.SECONDS)
    }

    fun stop() {
        stopped = true
        socket?.close(1000, "stopping")
        scheduler.shutdownNow()
    }

    /** Durable send: saved to the outbox, delivered now if connected, retried until acknowledged. */
    fun send(envelope: JSONObject) {
        outbox.add(envelope)
        if (connected && transmit(envelope.toString())) outbox.markSent(listOf(envelope.getString("id")))
    }

    /** Best-effort send for live-video signals (no point delivering them late). */
    fun sendNow(envelope: JSONObject): Boolean = connected && transmit(envelope.toString())

    private fun transmit(text: String): Boolean {
        val ok = socket?.send(text) == true
        if (ok) bytesSent.addAndGet(text.length.toLong())
        return ok
    }

    private fun flush() {
        if (!connected) return
        repeat(10) {
            val batch = outbox.pending(limit = 200, resendAfterMs = 20_000)
            if (batch.isEmpty()) return
            if (!transmit(JSONArray(batch).toString())) return
            outbox.markSent(batch.map { it.getString("id") })
        }
    }

    private fun connect() {
        if (stopped) return
        val wsUrl = serverUrl.replaceFirst("http", "ws") + "/ws/device?token=$deviceToken"
        socket = http.newWebSocket(Request.Builder().url(wsUrl).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                connected = true
                backoffSeconds = 1
                onConnectionChange(true)
                scheduler.execute { runCatching { flush() } }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
                val done = ArrayList<String>()
                for (key in listOf("ack", "duplicates")) {
                    msg.optJSONArray(key)?.let { a -> for (i in 0 until a.length()) done += a.getString(i) }
                }
                if (done.isNotEmpty()) outbox.acknowledge(done)
                if (msg.has("error")) Log.w(TAG, "backend: ${msg.optString("error")}")
                if (msg.has("type")) onMessage(msg) // command or signal
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "socket failure: ${t.message}")
                lost()
            }
        })
    }

    private fun lost() {
        if (connected) onConnectionChange(false)
        connected = false
        if (stopped) return
        val delay = backoffSeconds
        backoffSeconds = (backoffSeconds * 2).coerceAtMost(30)
        runCatching { scheduler.schedule({ connect() }, delay, TimeUnit.SECONDS) }
    }

    // ------------------------------------------------------------------ HTTP

    /** GET /v1/device/me: zones and privacy settings. Blocking. */
    fun deviceMe(): JSONObject? = runCatching {
        http.newCall(Request.Builder().url("$serverUrl/v1/device/me").header("Authorization", "Bearer $deviceToken").build())
            .execute().use { r -> if (r.isSuccessful) JSONObject(r.body!!.string()) else null }
    }.getOrNull()

    /** PUT /v1/device/zones: zones drawn on this phone's own screen. Blocking. */
    fun putZones(zones: JSONArray): Boolean = runCatching {
        val body = JSONObject().put("zones", zones).toString().toRequestBody("application/json".toMediaType())
        http.newCall(Request.Builder().url("$serverUrl/v1/device/zones").header("Authorization", "Bearer $deviceToken")
            .put(body).build()).execute().use { it.isSuccessful }
    }.getOrDefault(false)

    /** Upload a snapshot / clip. Blocking; returns true when stored (or already stored). */
    fun uploadClip(meta: JSONObject, contentType: String, file: File? = null, bytes: ByteArray? = null): Boolean {
        val media = contentType.toMediaType()
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("meta", meta.toString())
            .addFormDataPart("file", file?.name ?: "snapshot.jpg",
                file?.asRequestBody(media) ?: (bytes ?: ByteArray(0)).toRequestBody(media))
            .build()
        val req = Request.Builder().url("$serverUrl/v1/device/clips")
            .header("Authorization", "Bearer $deviceToken").post(body).build()
        return runCatching {
            http.newCall(req).execute().use { r ->
                if (!r.isSuccessful) Log.w(TAG, "upload ${meta.optString("kind")} failed: ${r.code} ${r.body?.string()}")
                r.isSuccessful
            }
        }.getOrDefault(false)
    }

    companion object {
        private const val TAG = "NoemaBackend"
        private val JSON = "application/json".toMediaType()

        /** Pair this phone with a code from the parent app. Blocking: call off the main thread. */
        fun pair(serverUrl: String, code: String, name: String, room: String): JSONObject {
            val body = JSONObject().put("code", code).put("name", name).put("room", room)
            val req = Request.Builder()
                .url(serverUrl.trimEnd('/') + "/v1/devices/pair")
                .post(body.toString().toRequestBody(JSON))
                .build()
            OkHttpClient().newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull()
                    throw IllegalStateException(detail?.takeIf { it.isNotBlank() } ?: "Pairing failed (${resp.code})")
                }
                return JSONObject(text)
            }
        }

        /** The parent's voice (an asset id, or "latest"). Blocking; null if there is none yet. */
        fun fetchVoice(serverUrl: String, deviceToken: String, which: String): ByteArray? {
            val req = Request.Builder()
                .url(serverUrl.trimEnd('/') + "/v1/device/voice/" + which)
                .header("Authorization", "Bearer $deviceToken")
                .build()
            return runCatching {
                OkHttpClient().newCall(req).execute().use { resp -> if (resp.isSuccessful) resp.body?.bytes() else null }
            }.getOrNull()
        }

        /** ICE servers for live video. Blocking. */
        fun rtcConfig(serverUrl: String, deviceToken: String): JSONObject {
            val req = Request.Builder()
                .url(serverUrl.trimEnd('/') + "/v1/device/rtc-config")
                .header("Authorization", "Bearer $deviceToken")
                .build()
            OkHttpClient().newCall(req).execute().use { resp ->
                return JSONObject(resp.body?.string().orEmpty().ifBlank { "{}" })
            }
        }
    }
}
