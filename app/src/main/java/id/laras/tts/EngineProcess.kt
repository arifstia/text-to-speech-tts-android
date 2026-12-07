package id.laras.tts

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import kotlin.concurrent.thread

/**
 * Menjalankan engine Laras yang ikut di dalam APK.
 *
 * Binary engine dibangun untuk Android (bionic) dan dipasang sebagai
 * `liblaras.so` di folder native library aplikasi, jadi boleh dieksekusi
 * langsung oleh proses aplikasi — tanpa Termux, tanpa Python.
 *
 * Port **diminta ke sistem** (bukan nomor tetap) supaya tidak mungkin menabrak
 * server lain di HP. Setelah menyala, identitas mesin diverifikasi lewat
 * `/health`: kalau yang menjawab bukan mesin kita, port itu ditinggalkan.
 */
object EngineProcess {

    /** Port yang benar-benar dipakai mesin aplikasi ini; 0 = belum menyala. */
    @Volatile
    var portAktif: Int = 0
        private set

    @Volatile
    private var proses: Process? = null

    @Volatile
    private var pembacaLog: Thread? = null

    /** Log sengaja di folder eksternal aplikasi supaya mudah dibuka pengelola berkas. */
    fun logFile(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "logs/engine.log")

    private fun prefs(context: Context) =
        context.getSharedPreferences("laras", Context.MODE_PRIVATE)

    private fun health(port: Int): JSONObject? = try {
        val koneksi = (URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection).apply {
            connectTimeout = 1_200
            readTimeout = 2_500
            requestMethod = "GET"
        }
        try {
            if (koneksi.responseCode != 200) {
                null
            } else {
                val teks = koneksi.inputStream.bufferedReader().use { it.readText() }
                runCatching { JSONObject(teks) }.getOrNull()
            }
        } finally {
            koneksi.disconnect()
        }
    } catch (_: Exception) {
        null
    }

    /** Apakah jawaban di [port] berasal dari mesin kita (bukan alat lain)? */
    private fun milikKita(context: Context, port: Int): Boolean {
        val o = health(port) ?: return false
        if (o.optString("engine") != "laras") return false
        val models = o.optJSONObject("backend")?.optString("models").orEmpty()
        if (models.isBlank()) return false
        val diMesin = runCatching { File(models).canonicalPath }.getOrDefault(models)
        return diMesin == EngineAssets.dirModel(context).canonicalPath
    }

    /** Minta satu port bebas ke sistem, hanya di loopback. */
    private fun portBebas(): Int =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    /**
     * Pastikan mesin kita hidup dan ketahui portnya.
     * Mesin yang sudah hidup dari sesi sebelumnya dipakai ulang.
     */
    fun pastikanHidup(context: Context) {
        // Mesin dari sesi aplikasi sebelumnya (port disimpan).
        val tersimpan = prefs(context).getInt("engine_port", 0)
        if (tersimpan != 0 && milikKita(context, tersimpan)) {
            portAktif = tersimpan
            return
        }

        val dirNative = context.applicationInfo.nativeLibraryDir
        val bin = File(dirNative, "liblaras.so")
        if (!bin.exists()) {
            throw IllegalStateException("Engine tidak ditemukan di APK ($dirNative)")
        }

        val model = EngineAssets.dirModel(context)
        val ref = EngineAssets.refUtama(context)
        val cache = File(context.filesDir, "cache").apply { mkdirs() }
        var pesanTerakhir = ""

        repeat(6) { percobaan ->
            val port = portBebas()

            val log = logFile(context)
            log.parentFile?.mkdirs()
            if (log.length() > 2_000_000) log.delete()

            val pb = ProcessBuilder(bin.absolutePath)
                .directory(context.filesDir)
                .redirectErrorStream(true)

            pb.environment().apply {
                put("PORT", port.toString())
                put("BIND", "127.0.0.1")
                put("MODELS_DIR", model.absolutePath)
                put("REF_WAV", ref.absolutePath)
                put("CACHE_DIR", cache.absolutePath)
                put("LOUDNESS", "-16")
                put("PEAK_DB", "-1.5")
                put("THREADS", "0")
                put("RUST_BACKTRACE", "1")
                put("ORT_DYLIB_PATH", File(dirNative, "libonnxruntime.so").absolutePath)
                val lama = get("LD_LIBRARY_PATH").orEmpty()
                put("LD_LIBRARY_PATH", if (lama.isBlank()) dirNative else "$dirNative:$lama")
            }

            val p = try {
                pb.start()
            } catch (e: Exception) {
                pesanTerakhir = "tidak bisa menjalankan engine: ${e.message}"
                return@repeat
            }
            proses = p

            pembacaLog = thread(isDaemon = true, name = "laras-log-$port") {
                try {
                    log.outputStream().bufferedWriter().use { tulis ->
                        p.inputStream.bufferedReader().useLines { baris ->
                            baris.forEach { tulis.appendLine(it); tulis.flush() }
                        }
                    }
                } catch (_: Exception) {
                    // Proses berhenti: tidak ada lagi yang perlu dibaca.
                }
            }

            // Tunggu sampai mesin benar-benar siap menerima permintaan.
            val batas = System.currentTimeMillis() + 120_000
            while (System.currentTimeMillis() < batas) {
                if (milikKita(context, port)) {
                    portAktif = port
                    prefs(context).edit().putInt("engine_port", port).apply()
                    return
                }
                if (!p.isAlive) {
                    pesanTerakhir = "engine berhenti saat mulai (percobaan ${percobaan + 1}, port $port). Log:\n" +
                        ekorLog(context)
                    break
                }
                Thread.sleep(400)
            }

            if (p.isAlive) {
                pesanTerakhir = "engine tidak merespons dalam 120 detik (percobaan ${percobaan + 1}, port $port). Log:\n" +
                    ekorLog(context)
            }
            runCatching { p.destroy() }
            proses = null
        }

        throw IllegalStateException("Mesin suara tidak bisa dinyalakan. $pesanTerakhir")
    }

    fun hentikan() {
        runCatching { proses?.destroy() }
        proses = null
        pembacaLog = null
        portAktif = 0
    }

    fun ekorLog(context: Context, baris: Int = 25): String = runCatching {
        logFile(context).readLines().takeLast(baris).joinToString("\n")
    }.getOrDefault("(log belum ada)")
}
