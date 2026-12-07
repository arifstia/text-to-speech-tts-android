package id.laras.tts

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

const val DEFAULT_SERVER_URL = "http://127.0.0.1:18080"

data class HistoryItem(
    val id: String,
    val text: String,
    val duration: String?,
    val created: String?,
)

/** Error HTTP dari server; [code] dipakai untuk membedakan mis. 404 (job hilang). */
class ApiException(val code: Int, message: String) : Exception(message)

/** Semua parameter sintesis dalam satu objek, supaya payload hanya dibangun di satu tempat. */
data class TtsParams(
    val text: String,
    val takes: Int,
    val voice: String? = null,
    val emotion: String = "natural",
    val speed: Float = 1.0f,
    val expressiveness: Float = 0.7f,
    val pauseScale: Float = 1.0f,
    val naturalness: Float = 0.85f,
    val prosody: Boolean = false,
    val storyPreset: String = "",
    val contextPauses: Boolean = true,
    val intonation: Boolean = true,
    val audioPreset: String = "natural",
) {
    fun toJson(): JSONObject {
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
        return payload
    }
}

/**
 * Rapikan alamat server yang diketik pengguna.
 * "192.168.1.5:8080" -> "http://192.168.1.5:8080". Mengembalikan null kalau tidak valid.
 */
fun normalizeBaseUrl(raw: String): String? {
    var s = raw.trim().trimEnd('/')
    if (s.isEmpty()) return null
    if (!s.contains("://")) s = "http://$s"
    val url = s.toHttpUrlOrNull() ?: return null
    if (url.scheme != "http" && url.scheme != "https") return null
    return url.toString().trimEnd('/')
}

/** Nama berkas lokal yang aman dari id audio (tanpa path / karakter aneh). */
fun audioFileName(id: String, format: String): String {
    val base = id.substringAfterLast('/')
        .removeSuffix(".wav")
        .removeSuffix(".mp3")
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
        .ifBlank { "audio" }
    return "$base.$format"
}

/**
 * Klien lokal: tidak ada server di luar aplikasi.
 *
 * Engine Laras berjalan di dalam HP (lihat [EngineProcess]) dan bicara lewat
 * HTTP loopback. Job sintesis, riwayat, dan penyimpanan audio dikelola di sini,
 * jadi aplikasi tetap punya progres, batal, dan riwayat seperti versi server.
 */
class ApiClient(
    @Volatile var baseUrl: String = DEFAULT_SERVER_URL,
    private val app: Context = AppCtx.context,
) {
    private val quick = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    /** Sintesis satu kalimat bisa puluhan detik: tanpa batas baca. */
    private val lambat = quick.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val json = "application/json; charset=utf-8".toMediaType()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val prefs get() = app.getSharedPreferences("laras", Context.MODE_PRIVATE)

    private fun dirAudio(): File = File(app.filesDir, "history").apply { mkdirs() }

    private fun fileAudio(id: String): File = File(dirAudio(), "$id.wav")

    private fun fileRiwayat(): File = File(app.filesDir, "history.json")

    /** Path referensi suara yang sedang dipakai. */
    fun refAktif(): String {
        val tersimpan = prefs.getString("ref_path", "").orEmpty()
        if (tersimpan.isNotBlank() && File(tersimpan).exists()) return tersimpan
        val bawaan = EngineAssets.refUtama(app)
        return bawaan.absolutePath
    }

    private fun dasar(): String {
        val port = EngineProcess.portAktif
        if (port == 0) throw ApiException(503, "mesin suara belum menyala")
        return "http://127.0.0.1:$port"
    }

    /** Mode mesin: "lokal" (di HP) atau "f5" (GPU lewat Space). */
    private fun modeF5(): Boolean = prefs.getString("engine_mode", "lokal") == "f5"

    private fun f5Base(): String = F5Client.rapikan(prefs.getString("f5_url", "").orEmpty())
        ?: throw ApiException(400, "Alamat F5 belum diisi. Buka Pengaturan → F5 di GPU.")

    suspend fun health(): JSONObject = withContext(Dispatchers.IO) {
        if (modeF5()) {
            val base = f5Base()
            return@withContext JSONObject()
                .put("ok", F5Client.terjangkau(base))
                .put("engine", "f5")
                .put("reference", "F5 · suara server")
                // Kuota GPU harian terbatas: jangan biarkan naskah 20 ribu karakter.
                .put("max_text_chars", 2_000)
        }
        val koneksi = java.net.URL("${dasar()}/health").openConnection() as java.net.HttpURLConnection
        try {
            koneksi.connectTimeout = 2_000
            koneksi.readTimeout = 4_000
            val teks = koneksi.inputStream.bufferedReader().use { it.readText() }
            val o = JSONObject(teks)
            o.put("reference", refAktif())
            if (o.optInt("max_text_chars", 0) <= 0) o.put("max_text_chars", 20_000)
            o
        } finally {
            koneksi.disconnect()
        }
    }

    // ------------------------------------------------------------------ job

    private class JobState(val id: String, val total: Int) {
        @Volatile var state: String = "running"
        @Volatile var percent: Double = 0.0
        @Volatile var phase: String = "menyiapkan"
        @Volatile var done: Int = 0
        @Volatile var elapsed: Double = 0.0
        @Volatile var audioId: String = ""
        @Volatile var duration: String = ""
        @Volatile var error: String = ""
        @Volatile var task: Job? = null

        fun keJson(): JSONObject = JSONObject()
            .put("job_id", id)
            .put("state", state)
            .put("percent", percent)
            .put("phase", phase)
            .put("done", done)
            .put("total", total)
            .put("elapsed", elapsed)
            .put("audio_id", audioId)
            .put("duration", duration)
            .put("error", error)
    }

    suspend fun startJob(params: TtsParams): String = withContext(Dispatchers.IO) {
        val kalimat = potongTeks(params.text)
        if (kalimat.isEmpty()) throw ApiException(400, "teks kosong")

        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val job = JobState(id = id, total = kalimat.size)
        job.phase = "memuat model"
        jobs[id] = job

        job.task = scope.launch {
            val mulai = System.currentTimeMillis()
            try {
                val jeda = (120 * params.pauseScale).toInt().coerceIn(0, 500)
                val hasil: Pcm

                if (modeF5()) {
                    // F5 di GPU: satu permintaan per kelompok kalimat supaya antrean
                    // GPU tidak dibayar berkali-kali untuk naskah panjang.
                    val base = f5Base()
                    val kelompok = kelompokkan(kalimat, 480)
                    val potongan = ArrayList<Pcm>(kelompok.size)
                    Catatan.tulis(app, "job $id F5: bagian=${kelompok.size} chars=${params.text.length}")

                    kelompok.forEachIndexed { i, isi ->
                        ensureActive()
                        job.phase = "F5 · bagian ${i + 1}/${kelompok.size}"
                        job.done = i
                        job.percent = (i.toDouble() / kelompok.size) * 90.0
                        job.elapsed = (System.currentTimeMillis() - mulai) / 1000.0

                        val wav = F5Client.sintesis(base, isi) { pesan -> job.phase = pesan }
                        potongan.add(wav)

                        job.done = i + 1
                        job.percent = ((i + 1).toDouble() / kelompok.size) * 90.0
                        job.elapsed = (System.currentTimeMillis() - mulai) / 1000.0
                    }
                    job.phase = "menggabungkan"
                    hasil = Wav.gabung(potongan, jeda)
                } else {
                    val ref = params.voice?.takeIf { it.isNotBlank() } ?: refAktif()
                    Catatan.tulis(
                        app,
                        "job $id mulai: kalimat=${kalimat.size} port=${EngineProcess.portAktif} ref=$ref " +
                            "ada=${File(ref).exists()}",
                    )
                    // Kalimat pendek: banyak kandidat supaya hasil terbaik bisa dipilih.
                    val takes = if (kalimat.size == 1) params.takes.coerceIn(1, 8) else 1
                    val potongan = ArrayList<Pcm>(kalimat.size)

                    kalimat.forEachIndexed { i, teks ->
                        job.phase = "kalimat ${i + 1}/${kalimat.size}"
                        job.done = i
                        job.percent = (i.toDouble() / kalimat.size) * 100.0
                        job.elapsed = (System.currentTimeMillis() - mulai) / 1000.0

                        val wav = sintesis(teks, ref, takes)
                        potongan.add(wav)

                        job.done = i + 1
                        job.percent = ((i + 1).toDouble() / kalimat.size) * 100.0
                        job.elapsed = (System.currentTimeMillis() - mulai) / 1000.0
                    }
                    job.phase = "menggabungkan"
                    hasil = Wav.gabung(potongan, jeda)
                }

                val tujuan = fileAudio(id)
                Wav.tulis(tujuan, hasil.data, hasil.sampleRate, 1)

                val durasi = String.format("%.2f", Wav.durasiDetik(hasil))
                tambahRiwayat(id, params.text, durasi)

                job.audioId = id
                job.duration = durasi
                job.percent = 100.0
                job.state = "done"
            } catch (e: CancellationException) {
                job.state = "cancelled"
                throw e
            } catch (e: Exception) {
                job.error = e.message ?: e.javaClass.simpleName
                job.state = "error"
            }
        }
        id
    }

    suspend fun jobStatus(jobId: String): JSONObject = withContext(Dispatchers.IO) {
        val job = jobs[jobId] ?: throw ApiException(404, "job tidak ditemukan")
        job.keJson()
    }

    suspend fun cancelJob(jobId: String) = withContext(Dispatchers.IO) {
        val job = jobs[jobId] ?: throw ApiException(404, "job tidak ditemukan")
        job.task?.cancel()
        job.state = "cancelled"
    }

    // ------------------------------------------------------------- sintesis

    /** Kirim satu kalimat ke engine, terima WAV. */
    private fun sintesis(teks: String, ref: String, takes: Int): Pcm {
        val payload = JSONObject()
            .put("text", teks)
            .put("takes", takes)
            .put("voice", ref)

        val req = Request.Builder()
            .url("${dasar()}/tts")
            .post(payload.toString().toRequestBody(json))
            .build()

        lambat.newCall(req).execute().use { resp ->
            val body = resp.body ?: throw ApiException(resp.code, "respons kosong")
            if (!resp.isSuccessful) {
                val isi = body.string()
                val r = File(ref)
                Catatan.tulis(
                    app,
                    "tts gagal HTTP ${resp.code}: ${isi.take(400)} | ref=$ref " +
                        "ada=${r.exists()} baca=${r.canRead()} ukuran=${r.length()} " +
                        "panjang_teks=${teks.length}",
                )
                throw ApiException(resp.code, isi.take(400))
            }
            val sementara = File(app.cacheDir, "tts-${System.nanoTime()}.wav")
            try {
                body.byteStream().use { masuk ->
                    sementara.outputStream().use { keluar -> masuk.copyTo(keluar) }
                }
                if (sementara.length() < 44) throw ApiException(500, "audio dari engine kosong")
                return Wav.baca(sementara)
            } finally {
                sementara.delete()
            }
        }
    }

    /** Uji cepat: satu kalimat pendek lewat mesin yang sedang aktif. */
    suspend fun ujiMesin(): String = withContext(Dispatchers.IO) {
        if (modeF5()) {
            val pcm = F5Client.sintesis(f5Base(), "Tes mesin suara.")
            val durasi = String.format("%.2f", Wav.durasiDetik(pcm))
            Catatan.tulis(app, "uji F5 OK: durasi=${durasi}s")
            return@withContext durasi
        }
        val ref = refAktif()
        val pcm = sintesis("Tes mesin suara.", ref, 1)
        val durasi = String.format("%.2f", Wav.durasiDetik(pcm))
        Catatan.tulis(app, "uji mesin OK: ref=$ref durasi=${durasi}s")
        durasi
    }

    /** Gabung kalimat jadi kelompok dengan batas karakter (untuk satu panggilan F5). */
    private fun kelompokkan(kalimat: List<String>, maks: Int): List<String> {
        val hasil = ArrayList<String>()
        var buf = StringBuilder()
        for (k in kalimat) {
            if (buf.isNotEmpty() && buf.length + 1 + k.length > maks) {
                hasil.add(buf.toString())
                buf = StringBuilder()
            }
            if (buf.isNotEmpty()) buf.append(' ')
            buf.append(k)
        }
        if (buf.isNotEmpty()) hasil.add(buf.toString())
        return hasil
    }

    /** Pecah naskah jadi kalimat yang ramah untuk model. */
    private fun potongTeks(teks: String, maks: Int = 220): List<String> {
        var t = teks.trim()
        if (t.isEmpty()) return emptyList()
        // Titik/tanya/seru yang menempel ke kata berikutnya diberi spasi.
        t = t.replace(Regex("([.!?])(?=[^\\s])"), "$1 ")
        t = t.replace(Regex("\\s+"), " ")

        val kalimat = t.split(Regex("(?<=[.!?])\\s+")).filter { it.isNotBlank() }
        val hasil = ArrayList<String>(kalimat.size)

        for (k in kalimat) {
            val bersih = k.trim()
            if (bersih.length <= maks) {
                hasil.add(bersih)
                continue
            }
            // Terlalu panjang: pecah di koma.
            var buf = ""
            for (bagian in bersih.split(Regex("(?<=,)\\s+"))) {
                buf = if (buf.isEmpty()) bagian else "$buf $bagian"
                if (buf.length >= maks) {
                    hasil.add(buf.trim())
                    buf = ""
                }
            }
            if (buf.isNotBlank()) hasil.add(buf.trim())
        }
        return hasil
    }

    // --------------------------------------------------------------- riwayat

    private fun bacaRiwayat(): JSONArray = try {
        val f = fileRiwayat()
        if (f.exists()) JSONArray(f.readText()) else JSONArray()
    } catch (_: Exception) {
        JSONArray()
    }

    private fun tulisRiwayat(arr: JSONArray) {
        runCatching { fileRiwayat().writeText(arr.toString()) }
    }

    private fun tambahRiwayat(id: String, teks: String, durasi: String) {
        val arr = bacaRiwayat()
        val baru = JSONArray()
        baru.put(
            JSONObject()
                .put("id", id)
                .put("text", teks)
                .put("duration", durasi)
                .put(
                    "created",
                    java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm", java.util.Locale.US)
                        .format(java.util.Date())
                )
        )
        for (i in 0 until arr.length()) baru.put(arr.getJSONObject(i))
        // Simpan maksimal 100 entri.
        val potong = JSONArray()
        for (i in 0 until minOf(baru.length(), 100)) potong.put(baru.getJSONObject(i))
        tulisRiwayat(potong)
    }

    suspend fun history(): List<HistoryItem> = withContext(Dispatchers.IO) {
        val arr = bacaRiwayat()
        (0 until arr.length()).mapNotNull { i ->
            runCatching {
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                if (id.isBlank()) return@runCatching null
                HistoryItem(
                    id = id,
                    text = o.optString("text"),
                    duration = o.optString("duration").takeIf { it.isNotBlank() },
                    created = o.optString("created").takeIf { it.isNotBlank() },
                )
            }.getOrNull()
        }.filter { fileAudio(it.id).exists() }
    }

    suspend fun downloadAudioTo(id: String, format: String, dir: File): File =
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            val sumber = fileAudio(id)
            if (!sumber.exists()) throw ApiException(404, "audio tidak ada")
            val tujuan = File(dir, audioFileName(id, format))
            if (tujuan.exists() && tujuan.length() == sumber.length()) return@withContext tujuan
            val sementara = File(dir, tujuan.name + ".part")
            sumber.copyTo(sementara, overwrite = true)
            tujuan.delete()
            if (!sementara.renameTo(tujuan)) {
                sementara.copyTo(tujuan, overwrite = true)
                sementara.delete()
            }
            tujuan
        }

    suspend fun deleteAudio(id: String) = withContext(Dispatchers.IO) {
        fileAudio(id).delete()
        val arr = bacaRiwayat()
        val sisa = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("id") != id) sisa.put(o)
        }
        tulisRiwayat(sisa)
    }

    // ------------------------------------------------------------- referensi

    suspend fun uploadReference(bytes: ByteArray, filename: String, mime: String): JSONObject =
        withContext(Dispatchers.IO) {
            val ekstensi = filename.substringAfterLast('.', "bin").lowercase()
            val sementara = File(app.cacheDir, "ref-upload.$ekstensi")
            try {
                sementara.writeBytes(bytes)
                val tujuan = File(EngineAssets.dirRef(app), "suara-${System.currentTimeMillis()}.wav")
                tujuan.parentFile?.mkdirs()
                AudioTranscoder.keWav24k(sementara, tujuan)
                val pcm = Wav.baca(tujuan)
                val durasi = Wav.durasiDetik(pcm)

                prefs.edit().putString("ref_path", tujuan.absolutePath).apply()
                Catatan.tulis(
                    app,
                    "referensi baru: ${tujuan.absolutePath} durasi=${String.format("%.2f", durasi)}s " +
                        "ukuran=${tujuan.length()}",
                )
                File(app.filesDir, "cache").listFiles()?.forEach { it.delete() }

                // Referensi lama tidak perlu disimpan lagi.
                EngineAssets.dirRef(app).listFiles()
                    ?.filter { it.absolutePath != tujuan.absolutePath && it.name != "suara.wav" }
                    ?.forEach { it.delete() }

                JSONObject()
                    .put("ok", true)
                    .put("reference", tujuan.name)
                    .put("duration_seconds", String.format("%.2f", durasi))
            } finally {
                sementara.delete()
            }
        }

    companion object {
        private val jobs = ConcurrentHashMap<String, JobState>()
    }
}
