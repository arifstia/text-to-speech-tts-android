package id.laras.tts

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** WAV PCM 16-bit mono yang ditulis engine. */
class Pcm(val data: ByteArray, val sampleRate: Int, val channels: Int)

private fun readIntLE(f: RandomAccessFile): Int {
    val b = ByteArray(4)
    f.readFully(b)
    return (b[0].toInt() and 0xFF) or
        ((b[1].toInt() and 0xFF) shl 8) or
        ((b[2].toInt() and 0xFF) shl 16) or
        ((b[3].toInt() and 0xFF) shl 24)
}

object Wav {

    fun baca(file: File): Pcm {
        RandomAccessFile(file, "r").use { f ->
            val header = ByteArray(12)
            f.readFully(header)
            require(String(header, 0, 4) == "RIFF" && String(header, 8, 4) == "WAVE") {
                "bukan berkas WAV"
            }
            var sampleRate = 24_000
            var channels = 1
            var bits = 16
            while (true) {
                val id = ByteArray(4)
                if (f.read(id) != 4) break
                val ukuran = readIntLE(f)
                val nama = String(id)
                when (nama) {
                    "fmt " -> {
                        val fmt = ByteArray(ukuran)
                        f.readFully(fmt)
                        val bb = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                        channels = bb.getShort(2).toInt()
                        sampleRate = bb.getInt(4)
                        bits = bb.getShort(14).toInt()
                    }

                    "data" -> {
                        val panjang = if (ukuran < 0 || ukuran > f.length()) {
                            (f.length() - f.filePointer).toInt()
                        } else {
                            ukuran
                        }
                        val data = ByteArray(panjang)
                        f.readFully(data)
                        return Pcm(data, sampleRate, channels)
                    }

                    else -> f.seek(f.filePointer + ukuran)
                }
                if (f.filePointer >= f.length()) break
            }
        }
        throw IllegalStateException("WAV tanpa blok data")
    }

    fun tulis(file: File, pcm: ByteArray, sampleRate: Int, channels: Int = 1, bits: Int = 16) {
        val byteRate = sampleRate * channels * bits / 8
        val blockAlign = channels * bits / 8
        file.parentFile?.mkdirs()
        file.outputStream().buffered().use { out ->
            val bb = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            bb.put("RIFF".toByteArray())
            bb.putInt(36 + pcm.size)
            bb.put("WAVE".toByteArray())
            bb.put("fmt ".toByteArray())
            bb.putInt(16)
            bb.putShort(1)
            bb.putShort(channels.toShort())
            bb.putInt(sampleRate)
            bb.putInt(byteRate)
            bb.putShort(blockAlign.toShort())
            bb.putShort(bits.toShort())
            bb.put("data".toByteArray())
            bb.putInt(pcm.size)
            out.write(bb.array())
            out.write(pcm)
        }
    }

    /** Sambung beberapa potongan PCM mono 16-bit, dengan jeda senyap di antaranya. */
    fun gabung(potongan: List<Pcm>, jedaMs: Int): Pcm {
        require(potongan.isNotEmpty()) { "tidak ada audio" }
        val sr = potongan.first().sampleRate
        val jeda = ByteArray(jedaMs.coerceAtLeast(0) * sr / 1000 * 2)
        val total = potongan.sumOf { it.data.size } + jeda.size * (potongan.size - 1)
        val keluar = ByteArray(total)
        var posisi = 0
        potongan.forEachIndexed { i, p ->
            System.arraycopy(p.data, 0, keluar, posisi, p.data.size)
            posisi += p.data.size
            if (i < potongan.size - 1 && jeda.isNotEmpty()) {
                System.arraycopy(jeda, 0, keluar, posisi, jeda.size)
                posisi += jeda.size
            }
        }
        return Pcm(keluar, sr, 1)
    }

    fun durasiDetik(p: Pcm): Double = p.data.size.toDouble() / (p.sampleRate * 2.0)
}

/**
 * Ubah audio apa pun yang bisa dibaca Android (mp3, m4a, ogg, flac, wav) menjadi
 * WAV 24 kHz mono 16-bit — format yang dipakai engine sebagai referensi suara.
 */
object AudioTranscoder {

    private const val TARGET_SR = 24_000

    fun keWav24k(sumber: File, tujuan: File, maksDetik: Double = 15.0) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(sumber.absolutePath)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i
                    format = f
                    break
                }
            }
            val fmt = format ?: throw IllegalStateException("berkas ini tidak berisi audio")
            extractor.selectTrack(track)

            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            val srcRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val srcChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)

            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()

            val mono = ArrayList<Short>(srcRate * 5)
            val info = MediaCodec.BufferInfo()
            var inputSelesai = false
            var outputSelesai = false
            val batasSample = (maksDetik * srcRate).toInt()

            while (!outputSelesai) {
                if (!inputSelesai) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val ukuran = extractor.readSampleData(buffer, 0)
                        if (ukuran < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputSelesai = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, ukuran, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                when (val outIndex = codec.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                    MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> Unit
                    else -> if (outIndex >= 0) {
                        val buffer = codec.getOutputBuffer(outIndex)!!
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val shorts = ShortArray(info.size / 2)
                        buffer.order(ByteOrder.nativeOrder()).asShortBuffer().get(shorts)
                        codec.releaseOutputBuffer(outIndex, false)

                        var i = 0
                        while (i + srcChannels <= shorts.size) {
                            var jumlah = 0
                            for (c in 0 until srcChannels) jumlah += shorts[i + c]
                            mono.add((jumlah / srcChannels).toShort())
                            i += srcChannels
                        }

                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputSelesai = true
                        if (mono.size >= batasSample) outputSelesai = true
                    }
                }
            }
            codec.stop()
            codec.release()

            require(mono.isNotEmpty()) { "audio kosong" }
            val asli = mono.toShortArray()
            val resample = resampleLinier(asli, srcRate, TARGET_SR)
            val bytes = ByteArray(resample.size * 2)
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            resample.forEach { bb.putShort(it) }
            Wav.tulis(tujuan, bytes, TARGET_SR)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun resampleLinier(data: ShortArray, dari: Int, ke: Int): ShortArray {
        if (dari == ke) return data
        val jumlah = (data.size.toDouble() * ke / dari).roundToInt().coerceAtLeast(1)
        val keluar = ShortArray(jumlah)
        for (i in 0 until jumlah) {
            val posisi = i.toDouble() * dari / ke
            val kiri = posisi.toInt().coerceIn(0, data.size - 1)
            val kanan = (kiri + 1).coerceAtMost(data.size - 1)
            val pecahan = posisi - kiri
            keluar[i] = (data[kiri] * (1 - pecahan) + data[kanan] * pecahan).roundToInt().toShort()
        }
        return keluar
    }
}
