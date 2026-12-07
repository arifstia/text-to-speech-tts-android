package id.laras.tts

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class TtsResult(val audio: ByteArray, val id: String, val duration: String)
data class HistoryItem(
    val id: String,
    val text: String,
    val duration: String?,
    val created: String?,
)

class ApiClient(
    // Server berjalan di Termux (loopback perangkat yang sama).
    var baseUrl: String = "http://127.0.0.1:8080",
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(1800, TimeUnit.SECONDS)  // teks panjang (video) bisa belasan menit
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    private val json = "application/json; charset=utf-8".toMediaType()

    @Volatile
    private var inFlight: Call? = null

    /** Hentikan permintaan sintesis yang sedang berjalan (dipanggil dari UI). */
    fun cancel() {
        inFlight?.cancel()
    }

    suspend fun health(): JSONObject = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url("$baseUrl/health").build()).execute().use {
            val body = it.body?.string().orEmpty()
            if (!it.isSuccessful) error("HTTP ${it.code}: ${body.take(200)}")
            JSONObject(body)
        }
    }

    suspend fun synthesize(
        text: String,
        takes: Int,
        voice: String? = null,
        emotion: String = "natural",
        speed: Float = 1.0f,
        expressiveness: Float = 0.7f,
        pauseScale: Float = 1.0f,
        naturalness: Float = 0.85f,
        prosody: Boolean = false,
        storyPreset: String = "",
        contextPauses: Boolean = true,
        intonation: Boolean = true,
        audioPreset: String = "natural",
    ): TtsResult =
        withContext(Dispatchers.IO) {
            val payload = JSONObject()
                .put("text", text)
                .put("takes", takes)
                .put("emotion", emotion)
                .put("speed", speed.toDouble())
                .put("expressiveness", expressiveness.toDouble())
                .put("pause_scale", pauseScale.toDouble())
                .put("naturalness", naturalness.toDouble())
                .put("prosody", prosody)
                .put("context_pauses", contextPauses)
                .put("intonation", intonation)
                .put("audio_preset", audioPreset)
            if (storyPreset.isNotBlank()) payload.put("story_preset", storyPreset)
            if (!voice.isNullOrBlank()) payload.put("voice", voice)
            val req = Request.Builder()
                .url("$baseUrl/tts")
                .post(payload.toString().toRequestBody(json))
                .build()
            val call = http.newCall(req)
            inFlight = call
            try {
                call.execute().use { resp ->
                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                    if (!resp.isSuccessful) {
                        error("HTTP ${resp.code}: ${String(bytes).take(300)}")
                    }
                    TtsResult(
                        audio = bytes,
                        id = resp.header("x-audio-id") ?: "",
                        duration = resp.header("x-duration") ?: "",
                    )
                }
            } finally {
                if (inFlight === call) inFlight = null
            }
        }

    /** Mulai sintesis sebagai job; progres dipantau lewat [jobStatus]. */
    suspend fun startJob(
        text: String,
        takes: Int,
        voice: String? = null,
        emotion: String = "natural",
        speed: Float = 1.0f,
        expressiveness: Float = 0.7f,
        pauseScale: Float = 1.0f,
        naturalness: Float = 0.85f,
        prosody: Boolean = false,
        storyPreset: String = "",
        contextPauses: Boolean = true,
        intonation: Boolean = true,
        audioPreset: String = "natural",
    ): String = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("text", text)
            .put("takes", takes)
            .put("emotion", emotion)
            .put("speed", speed.toDouble())
            .put("expressiveness", expressiveness.toDouble())
            .put("pause_scale", pauseScale.toDouble())
            .put("naturalness", naturalness.toDouble())
            .put("prosody", prosody)
            .put("context_pauses", contextPauses)
            .put("intonation", intonation)
            .put("audio_preset", audioPreset)
        if (storyPreset.isNotBlank()) payload.put("story_preset", storyPreset)
        if (!voice.isNullOrBlank()) payload.put("voice", voice)
        val req = Request.Builder()
            .url("$baseUrl/tts/job")
            .post(payload.toString().toRequestBody(json))
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}: ${body.take(300)}")
            JSONObject(body).optString("job_id")
        }
    }

    suspend fun jobStatus(jobId: String): JSONObject = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url("$baseUrl/tts/job/$jobId").build()).execute().use {
            val body = it.body?.string().orEmpty()
            if (!it.isSuccessful) error("HTTP ${it.code}: ${body.take(200)}")
            JSONObject(body)
        }
    }

    suspend fun cancelJob(jobId: String) = withContext(Dispatchers.IO) {
        http.newCall(
            Request.Builder().url("$baseUrl/tts/job/$jobId").delete().build()
        ).execute().use {
            if (!it.isSuccessful) error("HTTP ${it.code}: ${it.body?.string().orEmpty().take(200)}")
        }
    }

    suspend fun history(): List<HistoryItem> = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url("$baseUrl/history?limit=50").build()).execute().use {
            val body = it.body?.string().orEmpty()
            if (!it.isSuccessful) error("HTTP ${it.code}: ${body.take(200)}")
            val arr = JSONObject(body).optJSONArray("items") ?: JSONArray()
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                HistoryItem(
                    id = o.optString("id"),
                    text = o.optString("text"),
                    duration = if (o.isNull("duration")) null else o.optString("duration"),
                    created = o.optString("created"),
                )
            }
        }
    }

    suspend fun downloadAudio(id: String, format: String = "wav"): ByteArray =
        withContext(Dispatchers.IO) {
            http.newCall(Request.Builder().url("$baseUrl/audio/$id?format=$format").build())
                .execute().use {
                    val b = it.body?.bytes() ?: ByteArray(0)
                    if (!it.isSuccessful) error("HTTP ${it.code}: ${String(b).take(200)}")
                    b
                }
        }

    suspend fun deleteAudio(id: String) = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url("$baseUrl/audio/$id").delete().build())
            .execute().use {
                if (!it.isSuccessful) error("HTTP ${it.code}: ${it.body?.string().orEmpty().take(200)}")
            }
    }

    suspend fun uploadReference(bytes: ByteArray, filename: String, mime: String): JSONObject =
        withContext(Dispatchers.IO) {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file", filename,
                    bytes.toRequestBody(mime.toMediaType()),
                )
                .build()
            http.newCall(Request.Builder().url("$baseUrl/voice/reference").post(body).build())
                .execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) error("HTTP ${resp.code}: ${text.take(300)}")
                    JSONObject(text)
                }
        }
}
