package app.noema.family.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The app's live connection (/ws/app): receives every new envelope for the baby that this
 * user's role may see, and sends commands, acknowledgements and live-video signals.
 * Reconnects automatically.
 */
class LiveSocket(
    private val server: String,
    private val token: String,
    private val babyId: String,
    private val onMessage: (JSONObject) -> Unit,
    private val onConnected: (Boolean) -> Unit,
) {
    private val http = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var connected = false
    @Volatile private var closed = false
    private var backoff = 1L

    fun connect() {
        if (closed) return
        // Build as http(s) so OkHttp encodes the query, then switch the scheme to ws(s).
        val url = (server.trimEnd('/') + "/ws/app").toHttpUrl().newBuilder()
            .addQueryParameter("token", token).addQueryParameter("baby_id", babyId).build()
            .toString().replaceFirst("http", "ws")
        socket = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                connected = true
                backoff = 1
                onConnected(true)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { JSONObject(text) }.onSuccess(onMessage)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost()
        })
    }

    private fun lost() {
        if (connected) onConnected(false)
        connected = false
        if (closed) return
        val d = backoff
        backoff = (backoff * 2).coerceAtMost(30)
        runCatching { scheduler.schedule({ connect() }, d, TimeUnit.SECONDS) }
    }

    fun send(envelope: JSONObject): Boolean = connected && socket?.send(envelope.toString()) == true

    fun close() {
        closed = true
        socket?.close(1000, "bye")
        scheduler.shutdownNow()
    }
}
