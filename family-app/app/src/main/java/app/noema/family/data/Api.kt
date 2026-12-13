package app.noema.family.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.TimeUnit

class ApiException(val status: Int, message: String) : Exception(message)

/** REST client for the NOEMA backend (see backend/ and contract/README.md). */
class Api(val server: String, @Volatile var token: String? = null) {

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun url(path: String) = server.trimEnd('/') + path

    val authHeaders: Map<String, String> get() = token?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()

    private suspend fun call(method: String, path: String, body: Any? = null, query: Map<String, String> = emptyMap()): Any? =
        withContext(Dispatchers.IO) {
            val u = url(path).toHttpUrl().newBuilder().apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
            val rb = when (body) {
                null -> if (method == "GET") null else ByteArray(0).toRequestBody(null)
                else -> body.toString().toRequestBody(JSON)
            }
            val req = Request.Builder().url(u).method(method, rb).apply { authHeaders.forEach { (k, v) -> header(k, v) } }.build()
            http.newCall(req).execute().use { r ->
                val text = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    val detail = runCatching { JSONObject(text).opt("detail")?.toString() }.getOrNull()
                    throw ApiException(r.code, detail ?: "Error ${r.code}")
                }
                when {
                    text.isBlank() -> null
                    text.trimStart().startsWith("[") -> JSONArray(text)
                    else -> JSONObject(text)
                }
            }
        }

    private suspend fun obj(method: String, path: String, body: Any? = null, q: Map<String, String> = emptyMap()) =
        call(method, path, body, q) as JSONObject

    private suspend fun list(path: String, q: Map<String, String> = emptyMap()): List<JSONObject> =
        (call("GET", path, null, q) as JSONArray).let { a -> List(a.length()) { a.getJSONObject(it) } }

    // ---- auth
    suspend fun login(email: String, password: String) =
        obj("POST", "/v1/auth/login", JSONObject().put("email", email).put("password", password))

    suspend fun me() = obj("GET", "/v1/me")
    suspend fun registerPushToken(t: String) = call("POST", "/v1/me/push-tokens", JSONObject().put("token", t).put("platform", "android"))

    // ---- babies, devices, settings
    suspend fun babies() = list("/v1/babies")
    suspend fun devices(babyId: String) = list("/v1/babies/$babyId/devices")
    suspend fun pairingCode(babyId: String) = obj("POST", "/v1/babies/$babyId/pairing-codes")
    suspend fun rtcConfig() = obj("GET", "/v1/rtc-config")
    suspend fun settings(babyId: String) = obj("GET", "/v1/babies/$babyId/settings")
    suspend fun putSettings(babyId: String, s: JSONObject) = obj("PUT", "/v1/babies/$babyId/settings", s)
    suspend fun privacy(babyId: String) = obj("GET", "/v1/babies/$babyId/privacy")
    suspend fun insights(babyId: String) = obj("GET", "/v1/babies/$babyId/insights")
    suspend fun routine(babyId: String) = list("/v1/babies/$babyId/routine")
    suspend fun routineToday(babyId: String) = list("/v1/babies/$babyId/routine/today")
    suspend fun addRoutine(babyId: String, item: JSONObject) = obj("POST", "/v1/babies/$babyId/routine", item)
    suspend fun deleteRoutine(babyId: String, itemId: String) = call("DELETE", "/v1/babies/$babyId/routine/$itemId")
    suspend fun careSummary(babyId: String) = obj("GET", "/v1/babies/$babyId/care-summary")
    suspend fun caregiverInsights(babyId: String) = obj("GET", "/v1/babies/$babyId/caregiver-insights")
    suspend fun sos(babyId: String, note: String?) = obj("POST", "/v1/babies/$babyId/sos", JSONObject().apply { note?.let { put("note", it) } })
    suspend fun alertPrefs(babyId: String) = obj("GET", "/v1/babies/$babyId/me/alerts")
    suspend fun putAlertPrefs(babyId: String, p: JSONObject) = obj("PUT", "/v1/babies/$babyId/me/alerts", p)

    // ---- history
    suspend fun timeline(babyId: String, hoursBack: Long = 24) =
        list("/v1/babies/$babyId/timeline", mapOf("start" to ago(hoursBack * 3600), "limit" to "400"))

    suspend fun alerts(babyId: String) = list("/v1/babies/$babyId/alerts")

    suspend fun readings(babyId: String, minutesBack: Long = 30) =
        list("/v1/babies/$babyId/readings", mapOf("start" to ago(minutesBack * 60)))

    suspend fun clips(babyId: String, requestId: String? = null, kind: String? = null, hoursBack: Long = 24) =
        list("/v1/babies/$babyId/clips", buildMap {
            put("start", ago(hoursBack * 3600))
            requestId?.let { put("request_id", it) }
            kind?.let { put("kind", it) }
        })

    suspend fun sendEnvelope(babyId: String, envelope: JSONObject) = call("POST", "/v1/babies/$babyId/envelopes", envelope)

    /** Downloads a protected file (snapshot). */
    suspend fun bytes(path: String): ByteArray = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url(path)).apply { authHeaders.forEach { (k, v) -> header(k, v) } }.build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw ApiException(r.code, "Error ${r.code}")
            r.body!!.bytes()
        }
    }

    private fun ago(seconds: Long) = Instant.now().minusSeconds(seconds).toString()

    companion object {
        private val JSON = "application/json".toMediaType()
    }
}
