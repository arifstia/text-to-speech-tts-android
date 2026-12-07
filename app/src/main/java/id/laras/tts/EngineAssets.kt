package id.laras.tts

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Berkas model ONNX yang diunduh aplikasi saat pertama dibuka.
 *
 * Sumber: https://huggingface.co/anak10thn/pocket-tts-indonesian (CC-BY-4.0).
 * Ukuran dan sha256 diambil dari manifes resmi engine Laras, jadi berkas yang
 * rusak/terpotong tidak akan pernah dipakai.
 */
object EngineAssets {

    data class Berkas(val nama: String, val ukuran: Long, val sha256: String)

    private const val AKAR = "https://huggingface.co/anak10thn/pocket-tts-indonesian/resolve/main/onnx/"

    val MANIFES = listOf(
        Berkas("flow_lm_main_int8.onnx", 75_865_936, "dba97a71fdb9f099165298f930936d170a42d14967d1fb0ab6853a84a7fef026"),
        Berkas("mimi_encoder.onnx", 39_259_746, "ec1ec959af10d161776a4385043448409e371312ceed5d7ff2ee7e47c24b766a"),
        Berkas("mimi_decoder_int8.onnx", 22_616_918, "a05a81992037d3322e8945c3c7884e7a1f31b31932bdb550e5ee2861f2a6f79d"),
        Berkas("text_conditioner.onnx", 16_388_310, "f3927e4c01994d1aaad306820aead1033cabc30bb3ac43469ff9919a3d2006e7"),
        Berkas("flow_lm_flow_int8.onnx", 9_935_594, "5160e2a82d0ce3839c048b3da413ab8c2fa330202a7dd00b55fe81934b8e0791"),
        Berkas("tokenizer.model", 311_347, "3ae0af2658bf8f54c6720603b4d965cad97d67cb0f245636d0eb23ff4f865fd8"),
        Berkas("bos_before_voice.npy", 4_224, "2c52fe74873052f8daa1d0e6ff079c474b184ec2165c20cc4e5bca41ff9bbf0c"),
        Berkas("VALIDATION.txt", 2_494, "adaee7c240d0a5a7cdb9642e8da7be766705fb3ef7cac534fd58899ca39357ca"),
        Berkas("bundle.json", 497, "a777975cbbd61eaab340fcfeb71b2f77f2f8f236ce296657587db1769faeb710"),
    )

    val TOTAL_BYTE: Long = MANIFES.sumOf { it.ukuran }

    fun dirModel(context: Context): File = File(context.filesDir, "models")

    fun dirRef(context: Context): File = File(context.filesDir, "ref")

    fun refUtama(context: Context): File = File(dirRef(context), "suara.wav")

    /** Semua berkas ada dan ukurannya pas. Pemeriksaan sha penuh dilakukan saat unduh. */
    fun siap(context: Context): Boolean {
        val dir = dirModel(context)
        return MANIFES.all { File(dir, it.nama).length() == it.ukuran }
    }

    /** Berapa byte yang sudah ada di disk (untuk melanjutkan unduhan). */
    fun terunduh(context: Context): Long {
        val dir = dirModel(context)
        return MANIFES.sumOf { b ->
            val f = File(dir, b.nama)
            if (f.length() == b.ukuran) b.ukuran else 0L
        }
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    /**
     * Unduh semua berkas yang belum lengkap. [onProgress] dipanggil dengan
     * (byte selesai, byte total, nama berkas yang sedang diunduh).
     */
    suspend fun unduh(
        context: Context,
        onProgress: (selesai: Long, total: Long, berkas: String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val dir = dirModel(context)
        dir.mkdirs()
        var selesai = terunduh(context)
        onProgress(selesai, TOTAL_BYTE, "")

        for (b in MANIFES) {
            val tujuan = File(dir, b.nama)
            if (tujuan.length() == b.ukuran) continue

            val sementara = File(dir, b.nama + ".part")
            var coba = 0
            while (true) {
                coba++
                try {
                    unduhSatu(b, sementara) { bertambah ->
                        selesai += bertambah
                        onProgress(selesai.coerceAtMost(TOTAL_BYTE), TOTAL_BYTE, b.nama)
                    }
                    if (sementara.length() != b.ukuran) {
                        throw IllegalStateException("ukuran ${b.nama} tidak sesuai")
                    }
                    if (sha256(sementara) != b.sha256) {
                        sementara.delete()
                        throw IllegalStateException("sha256 ${b.nama} tidak cocok")
                    }
                    tujuan.delete()
                    if (!sementara.renameTo(tujuan)) {
                        sementara.copyTo(tujuan, overwrite = true)
                        sementara.delete()
                    }
                    break
                } catch (e: Exception) {
                    // Bagian yang sudah masuk tetap dihitung; ulangi dari sisa.
                    val ada = if (sementara.exists()) sementara.length() else 0L
                    selesai -= ada
                    if (coba >= 3) throw e
                    kotlinx.coroutines.delay(1_500L * coba)
                }
            }
            selesai = terunduh(context)
            onProgress(selesai, TOTAL_BYTE, b.nama)
        }
    }

    /** Unduh satu berkas dengan dukungan lanjut-unduh (HTTP Range). */
    private fun unduhSatu(b: Berkas, tujuan: File, onTambah: (Long) -> Unit) {
        if (tujuan.exists() && tujuan.length() > b.ukuran) tujuan.delete()
        var mulai = if (tujuan.exists()) tujuan.length() else 0L

        val req = Request.Builder()
            .url(AKAR + b.nama)
            .apply { if (mulai > 0) header("Range", "bytes=$mulai-") }
            .build()

        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} untuk ${b.nama}")
            val body = resp.body ?: throw IllegalStateException("respons kosong untuk ${b.nama}")

            // Server bisa mengabaikan Range dan mengirim berkas utuh. Kalau itu
            // terjadi, buang potongan lama supaya berkas tidak jadi ganda.
            val lanjut = mulai > 0 && resp.code == 206
            if (mulai > 0 && !lanjut) {
                onTambah(-mulai)
                tujuan.delete()
                mulai = 0L
            }

            body.byteStream().use { masuk ->
                java.io.FileOutputStream(tujuan, lanjut).use { keluar ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = masuk.read(buf)
                        if (n <= 0) break
                        keluar.write(buf, 0, n)
                        onTambah(n.toLong())
                    }
                }
            }
        }
    }

    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { masuk ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = masuk.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Salin rekaman referensi bawaan supaya engine langsung bisa dipakai. */
    fun siapkanRefBawaan(context: Context) {
        val tujuan = refUtama(context)
        if (tujuan.exists() && tujuan.length() > 10_000) return
        tujuan.parentFile?.mkdirs()
        context.assets.open("ref/suara.wav").use { masuk ->
            tujuan.outputStream().use { keluar -> masuk.copyTo(keluar) }
        }
    }
}
