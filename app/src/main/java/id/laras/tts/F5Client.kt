package id.laras.tts

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Kesalahan dari sisi server F5 (Space GPU), pesannya sudah ramah dibaca. */
class F5Exception(message: String) : Exception(message)

/**
 * Klien untuk Space Hugging Face yang menjalankan F5-TTS di GPU.
 *
 * Protokolnya protokol Gradio biasa (dua langkah):
 *   POST /gradio_api/call/tts            -> {"event_id": "..."}
 *   GET  /gradio_api/call/tts/{id}       -> aliran SSE, event "complete" berisi audio
 *
 * Server F5 memakai satu suara tetap (ref12.wav di sisi server), jadi aplikasi
 * cukup mengirim teks. Hasilnya WAV 24 kHz mono yang sama dengan mesin lokal.
 */
object F5Client {

    /** Antrean GPU bisa lama, tapi heartbeat Gradio datang tiap 15 detik. */
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(150, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val httpCepat = http.newBuilder()
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    private val json = "application/json; charset=utf-8".toMediaType()

    /**
     * Rapikan alamat Space yang ditempel pengguna:
     * `nama-space.hf.space`, `https://.../`, `.../gradio_api` semua diterima.
     */
    fun rapikan(raw: String): String? {
        var s = raw.trim().trimEnd('/')
        if (s.isEmpty()) return null
        if (!s.contains("://")) s = "https://$s"
        val url = s.toHttpUrlOrNull() ?: return null
        if (url.scheme != "http" && url.scheme != "https") return null
        return url.toString().trimEnd('/').removeSuffix("/gradio_api").trimEnd('/')
    }

    /** Apakah Space hidup dan punya endpoint `tts`? Dipakai untuk label status. */
    fun terjangkau(base: String): Boolean {
        val info = runCatching {
            val req = Request.Builder().url("$base/gradio_api/info").get().build()
            httpCepat.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val teks = resp.body?.string().orEmpty()
                    if (teks.contains("\"tts\"")) return@use true
                }
                false
            }
        }.getOrDefault(false)
        if (info) return true
        return runCatching {
            val req = Request.Builder().url("$base/").get().build()
            httpCepat.newCall(req).execute().use { it.isSuccessful || it.code in 300..399 }
        }.getOrDefault(false)
    }

    /** Sintesis satu potong teks di GPU. Melempar [F5Exception] kalau gagal. */
    fun sintesis(base: String, teks: String, kabar: (String) -> Unit = {}): Pcm {
        kabar("F5 · mengirim ke GPU")
        val mulai = mulaiTugas(base, teks)
        kabar("F5 · menunggu GPU (antrean)")
        val keluaran = tungguHasil(mulai.first, mulai.second, kabar)
        val sumber = cariAlamatAudio(base, keluaran)
            ?: throw F5Exception("Server F5 tidak mengirim berkas audio.")

        kabar("F5 · mengunduh hasil")
        val bytes = unduh(sumber)
        if (bytes.size < 44) throw F5Exception("Audio dari server F5 kosong.")
        val sementara = File(AppCtx.context.cacheDir, "f5-${System.nanoTime()}.wav")
        return try {
            sementara.writeBytes(bytes)
            Wav.baca(sementara)
        } catch (e: Exception) {
            val awal = String(bytes.copyOfRange(0, minOf(16, bytes.size)), Charsets.ISO_8859_1)
            throw F5Exception(
                "Jawaban server bukan WAV (${bytes.size} byte, awal: " +
                    awal.replace(Regex("[^\\x20-\\x7E]"), ".") + ")."
            )
        } finally {
            sementara.delete()
        }
    }

    // -------------------------------------------------------------- protokol

    /** Langkah 1: minta tugas, terima event_id. */
    private fun mulaiTugas(base: String, teks: String): Pair<String, String> {
        val isi = JSONObject().put("data", JSONArray().put(teks)).toString()
        var pesanTerakhir = ""

        for (awalan in listOf("/gradio_api/call/tts", "/call/tts")) {
            val alamat = base + awalan
            val req = Request.Builder()
                .url(alamat)
                .post(isi.toRequestBody(json))
                .build()

            val jawab = runCatching { http.newCall(req).execute() }.getOrElse { e ->
                throw F5Exception(
                    "Tidak bisa menghubungi server F5 (${e.message ?: "jaringan"}). " +
                        "Kalau Space baru dibuka, tunggu 1–2 menit lalu coba lagi."
                )
            }
            jawab.use { resp ->
                val badan = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val id = runCatching { JSONObject(badan).optString("event_id") }.getOrDefault("")
                    if (id.isNotBlank()) return alamat to id
                    pesanTerakhir = "jawaban tak dikenal"
                } else if (resp.code == 404) {
                    pesanTerakhir = "endpoint tts tidak ada"
                } else {
                    throw F5Exception(pesanHttp(resp.code, badan))
                }
            }
        }
        throw F5Exception("Server F5 menolak permintaan ($pesanTerakhir).")
    }

    /**
     * Langkah 2: ikuti aliran SSE sampai event `complete`.
     * Koneksi bisa putus saat Space bangun; tugasnya tetap ada di antrean,
     * jadi cukup sambung ulang dengan event_id yang sama.
     */
    private fun tungguHasil(callUrl: String, eventId: String, kabar: (String) -> Unit): JSONArray {
        var terakhir: Exception? = null
        repeat(3) { percobaan ->
            try {
                return ikutiAliran(callUrl, eventId, kabar)
            } catch (e: F5Exception) {
                throw e
            } catch (e: Exception) {
                terakhir = e
                kabar("F5 · koneksi terputus, menyambung lagi (${percobaan + 1}/3)")
                runCatching { Thread.sleep(3_000) }
            }
        }
        throw F5Exception(
            "Koneksi ke F5 terputus (${terakhir?.message ?: "timeout"}). " +
                "Coba lagi; kalau Space baru bangun, beri waktu 1–2 menit."
        )
    }

    private fun ikutiAliran(callUrl: String, eventId: String, kabar: (String) -> Unit): JSONArray {
        val req = Request.Builder().url("$callUrl/$eventId").get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw F5Exception(pesanHttp(resp.code, resp.body?.string().orEmpty()))
            }
            val sumber = resp.body?.source() ?: throw F5Exception("Respons server F5 kosong.")
            var event = ""
            val data = StringBuilder()

            while (true) {
                val baris = sumber.readUtf8Line() ?: break
                when {
                    baris.startsWith("event:") -> event = baris.removePrefix("event:").trim()
                    baris.startsWith("data:") -> {
                        if (data.isNotEmpty()) data.append('\n')
                        data.append(baris.removePrefix("data:").trim())
                    }

                    baris.isBlank() -> {
                        val isi = data.toString()
                        when (event) {
                            "complete" -> return runCatching { JSONArray(isi) }
                                .getOrElse { throw F5Exception("Hasil F5 tidak bisa dibaca.") }

                            "error" -> throw F5Exception(pesanError(isi))
                            "generating" -> kabar("F5 · membuat suara")
                        }
                        event = ""
                        data.setLength(0)
                    }
                }
            }
            throw F5Exception("Server F5 tidak mengirim hasil (koneksi tertutup).")
        }
    }

    /** Ambil alamat unduhan audio dari data keluaran Gradio. */
    private fun cariAlamatAudio(base: String, keluaran: JSONArray): String? {
        if (keluaran.length() == 0) return null
        fun dari(nilai: Any?): String? = when (nilai) {
            is JSONObject -> {
                val url = nilai.optString("url")
                val path = nilai.optString("path")
                when {
                    url.isNotBlank() -> absolutkan(base, url)
                    path.isNotBlank() -> "$base/gradio_api/file=$path"
                    else -> null
                }
            }

            is JSONArray -> if (nilai.length() > 0) dari(nilai.opt(0)) else null
            is String -> nilai.takeIf { it.startsWith("http") }
            else -> null
        }
        return dari(keluaran.opt(0))
    }

    private fun absolutkan(base: String, url: String): String =
        if (url.startsWith("/")) base + url else url

    private fun unduh(alamat: String): ByteArray {
        val req = Request.Builder().url(alamat).get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw F5Exception(pesanHttp(resp.code, ""))
            return resp.body?.bytes() ?: throw F5Exception("Berkas audio dari F5 kosong.")
        }
    }

    // ---------------------------------------------------------------- pesan

    private fun pesanHttp(code: Int, badan: String): String {
        val cuplikan = badan.trim().take(300)
        val arti = when (code) {
            401, 403 -> "Space tidak publik atau butuh login."
            404 -> "Alamat Space tidak ditemukan."
            429 -> "Terlalu banyak permintaan, coba lagi sebentar."
            in 500..599 -> "Server F5 sedang sibuk / menyala. Coba lagi."
            else -> "Server F5 menolak permintaan."
        }
        return if (cuplikan.isBlank()) "$arti (HTTP $code)" else "$arti (HTTP $code) $cuplikan"
    }

    private fun pesanError(data: String): String {
        fun dari(nilai: Any?): String = when (nilai) {
            is JSONObject -> nilai.optString("error").ifBlank {
                nilai.optString("message").ifBlank { nilai.toString() }
            }

            null -> ""
            else -> nilai.toString()
        }
        val teks = runCatching { dari(JSONArray(data).opt(0)) }
            .recoverCatching { dari(JSONObject(data)) }
            .getOrElse { data }
        return "F5 gagal membuat suara: " + teks.take(300)
    }
}
