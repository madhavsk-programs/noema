package app.noema.family.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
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
    suspend fun setAlertsPaused(babyId: String, paused: Boolean) =
        obj("PUT", "/v1/babies/$babyId/me/alerts/paused", JSONObject().put("paused", paused))

    // ---- medicines and health (Phase 6)
    suspend fun medicines(babyId: String) = list("/v1/babies/$babyId/medicines")
    suspend fun addMedicine(babyId: String, m: JSONObject) = obj("POST", "/v1/babies/$babyId/medicines", m)
    suspend fun editMedicine(babyId: String, id: String, m: JSONObject) = obj("PUT", "/v1/babies/$babyId/medicines/$id", m)
    suspend fun approveMedicine(babyId: String, id: String) = obj("POST", "/v1/babies/$babyId/medicines/$id/approve")
    suspend fun stopMedicine(babyId: String, id: String) = obj("POST", "/v1/babies/$babyId/medicines/$id/stop")
    suspend fun deleteMedicine(babyId: String, id: String) = call("DELETE", "/v1/babies/$babyId/medicines/$id")
    suspend fun dosesToday(babyId: String) = list("/v1/babies/$babyId/doses/today")
    suspend fun scanPrescription(babyId: String, jpeg: ByteArray) = upload("/v1/babies/$babyId/prescriptions/scan", jpeg, emptyMap())
    suspend fun uploadPhoto(babyId: String, jpeg: ByteArray, kind: String) =
        upload("/v1/babies/$babyId/photos", jpeg, mapOf("kind" to kind)).getString("photo_id")
    suspend fun healthProfile(babyId: String) = obj("GET", "/v1/babies/$babyId/health-profile")
    suspend fun putHealthProfile(babyId: String, p: JSONObject) = obj("PUT", "/v1/babies/$babyId/health-profile", p)
    suspend fun emergencyCard(babyId: String) = obj("GET", "/v1/babies/$babyId/emergency-card")
    suspend fun vaccines(babyId: String) = obj("GET", "/v1/babies/$babyId/vaccines")
    suspend fun markVaccine(babyId: String, code: String, body: JSONObject) = obj("PUT", "/v1/babies/$babyId/vaccines/$code", body)
    suspend fun unmarkVaccine(babyId: String, code: String) = call("DELETE", "/v1/babies/$babyId/vaccines/$code")
    suspend fun growth(babyId: String) = obj("GET", "/v1/babies/$babyId/growth")
    suspend fun milestones(babyId: String) = obj("GET", "/v1/babies/$babyId/milestones")
    suspend fun markMilestone(babyId: String, code: String) = obj("PUT", "/v1/babies/$babyId/milestones/$code", JSONObject())
    suspend fun unmarkMilestone(babyId: String, code: String) = call("DELETE", "/v1/babies/$babyId/milestones/$code")

    // ---- home (overhaul): everything the home screen shows, in one call
    suspend fun home(babyId: String, lang: String) = obj("GET", "/v1/babies/$babyId/home", null, mapOf("lang" to lang))

    // ---- doctor and reports (Phase 8)
    suspend fun reportPdf(babyId: String, days: Int): ByteArray = bytes("/v1/babies/$babyId/report.pdf?days=$days")
    suspend fun trends(babyId: String, days: Int) = obj("GET", "/v1/babies/$babyId/trends", null, mapOf("days" to "$days"))
    suspend fun adherence(babyId: String, days: Int) = obj("GET", "/v1/babies/$babyId/adherence", null, mapOf("days" to "$days"))
    suspend fun doctorSummary(babyId: String) = obj("GET", "/v1/babies/$babyId/doctor-summary")
    suspend fun cryPatterns(babyId: String, days: Int, lang: String) =
        obj("GET", "/v1/babies/$babyId/cry-patterns", null, mapOf("days" to "$days", "lang" to lang))
    suspend fun shareReport(babyId: String, days: Int) = obj("POST", "/v1/babies/$babyId/report/share", JSONObject().put("days", days))

    // ---- NOEMA-Reasoner and voice (Phase 7)
    suspend fun patchMe(body: JSONObject) = obj("PATCH", "/v1/me", body)
    suspend fun story(babyId: String, day: String?, lang: String) =
        obj("GET", "/v1/babies/$babyId/story", null, buildMap { put("lang", lang); day?.let { put("day", it) } })
    suspend fun ask(babyId: String, question: String, lang: String, assistant: Boolean = false) =
        obj("POST", "/v1/babies/$babyId/ask", JSONObject().put("question", question).put("lang", lang).put("assistant", assistant))
    suspend fun alertText(babyId: String, alertId: String, lang: String) =
        obj("GET", "/v1/babies/$babyId/alerts/$alertId/text", null, mapOf("lang" to lang))
    suspend fun voiceStatus() = obj("GET", "/v1/voice/status")
    suspend fun speak(text: String, babyId: String? = null, parentVoice: Boolean = false): ByteArray = withContext(Dispatchers.IO) {
        val body = JSONObject().put("text", text).put("parent_voice", parentVoice).apply { babyId?.let { put("baby_id", it) } }
        val req = Request.Builder().url(url("/v1/voice/speak")).post(body.toString().toRequestBody(JSON))
            .apply { authHeaders.forEach { (k, v) -> header(k, v) } }.build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw ApiException(r.code, "Error ${r.code}")
            r.body!!.bytes()
        }
    }
    suspend fun voiceAssets(babyId: String) = list("/v1/babies/$babyId/voice/assets")
    suspend fun addRecording(babyId: String, m4a: ByteArray, title: String, speaker: String? = null, consent: Boolean = true) =
        upload("/v1/babies/$babyId/voice/recordings", m4a, buildMap {
            put("title", title); put("clone", "true"); put("consent", consent.toString()); speaker?.let { put("speaker", it) }
        }, "audio/mp4", "voice.m4a")
    suspend fun familyVoice(babyId: String) = obj("GET", "/v1/babies/$babyId/voice/family")
    suspend fun makeLullaby(babyId: String, song: String, voice: String) =
        obj("POST", "/v1/babies/$babyId/voice/lullaby", JSONObject().put("song", song).put("voice", voice))
    suspend fun makeSoothe(babyId: String, lang: String) = obj("POST", "/v1/babies/$babyId/voice/soothe", JSONObject().put("lang", lang))
    suspend fun deleteVoiceAsset(babyId: String, id: String) = call("DELETE", "/v1/babies/$babyId/voice/assets/$id")
    suspend fun voiceNotes(babyId: String, lang: String) = list("/v1/babies/$babyId/voice-notes", mapOf("lang" to lang))
    suspend fun sendVoiceNote(babyId: String, m4a: ByteArray, to: String) =
        upload("/v1/babies/$babyId/voice-notes", m4a, mapOf("to" to to), "audio/mp4", "note.m4a")

    /** Multipart upload of a JPEG (prescriptions, dose proof, symptoms, certificates). */
    private suspend fun upload(path: String, bytes: ByteArray, fields: Map<String, String>, type: String = "image/jpeg",
                               filename: String = "photo.jpg"): JSONObject = withContext(Dispatchers.IO) {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).apply {
            fields.forEach { (k, v) -> addFormDataPart(k, v) }
            addFormDataPart("file", filename, bytes.toRequestBody(type.toMediaType()))
        }.build()
        val req = Request.Builder().url(url(path)).post(body).apply { authHeaders.forEach { (k, v) -> header(k, v) } }.build()
        val slow = http.newBuilder().readTimeout(90, TimeUnit.SECONDS).build()  // reading a prescription takes a while
        slow.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val detail = runCatching { JSONObject(text).opt("detail")?.toString() }.getOrNull()
                throw ApiException(r.code, detail ?: "Error ${r.code}")
            }
            JSONObject(text)
        }
    }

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
