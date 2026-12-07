package id.laras.tts

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Catatan kecil untuk masalah runtime. Ditulis di folder eksternal aplikasi
 * supaya bisa dibuka lewat pengelola berkas tanpa root dan tanpa kabel:
 * `Android/data/id.laras.tts/files/logs/app.log`.
 */
object Catatan {

    fun tulis(context: Context, pesan: String) {
        runCatching {
            val f = File(context.getExternalFilesDir(null) ?: context.filesDir, "logs/app.log")
            f.parentFile?.mkdirs()
            if (f.length() > 1_000_000) f.delete()
            val waktu = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            f.appendText("$waktu  $pesan\n")
        }
    }
}
