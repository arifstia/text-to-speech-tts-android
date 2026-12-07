package id.laras.tts

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.max

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppCtx.pasang(this)
        enableEdgeToEdge()
        setContent {
            LarasTheme {
                LarasRoot()
            }
        }
    }
}

private val emotions = listOf(
    "natural" to "Natural",
    "sad" to "Sedih",
    "happy" to "Ceria",
    "curious" to "Penasaran",
    "serious" to "Serius",
    "dramatic" to "Dramatis",
    "calm" to "Tenang",
)

private val audioPresets = listOf(
    "original" to "Original",
    "natural" to "Natural",
    "clear" to "Clear",
    "soft" to "Soft",
)

private val storyPresets = listOf(
    "natural_story" to "Natural",
    "emotional_story" to "Emosional",
    "dramatic_story" to "Dramatis",
    "casual_conversation" to "Santai",
)

private val samples = listOf(
    "Sapaan" to "Halo, selamat pagi! Apa kabar hari ini?",
    "Narasi" to "Pagi itu langit masih gelap. Ia menyalakan lampu, lalu mulai menulis cerita yang lama tertunda.",
    "Tanya" to "Kamu sudah makan? Aku tunggu di depan, ya.",
)

@Composable
fun LarasApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(context) }
    val client = remember { ApiClient() }
    val audioDir = remember { File(context.cacheDir, "audio") }

    var text by rememberSaveable { mutableStateOf(prefs.text) }
    var takes by rememberSaveable { mutableStateOf(prefs.takes) }
    var busy by remember { mutableStateOf(false) }
    var synthesizing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var uploading by remember { mutableStateOf(false) }
    var status by remember {
        mutableStateOf(
            if (prefs.engineMode == "f5") "Siap. F5 di GPU"
            else "Siap. Mesin suara di HP ini"
        )
    }
    var tone by remember { mutableStateOf(Tone.NEUTRAL) }

    var audioFile by remember { mutableStateOf<File?>(null) }
    var audioPath by rememberSaveable { mutableStateOf("") }
    var lastId by rememberSaveable { mutableStateOf("") }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var durationMs by rememberSaveable { mutableStateOf(0) }
    var positionMs by remember { mutableStateOf(0) }

    var history by remember { mutableStateOf(listOf<HistoryItem>()) }
    var serverOk by remember { mutableStateOf<Boolean?>(null) }
    var referenceName by remember { mutableStateOf("") }
    var maxChars by remember { mutableStateOf(20000) }

    var emotion by rememberSaveable { mutableStateOf(prefs.emotion) }
    var audioPreset by rememberSaveable { mutableStateOf(prefs.audioPreset) }
    var storyPreset by rememberSaveable { mutableStateOf(prefs.storyPreset) }
    var speed by rememberSaveable { mutableStateOf(prefs.speed) }
    var expr by rememberSaveable { mutableStateOf(prefs.expr) }
    var pauseScale by rememberSaveable { mutableStateOf(prefs.pauseScale) }
    var naturalness by rememberSaveable { mutableStateOf(prefs.naturalness) }
    var contextPauses by rememberSaveable { mutableStateOf(prefs.contextPauses) }
    var intonation by rememberSaveable { mutableStateOf(prefs.intonation) }
    var prosody by rememberSaveable { mutableStateOf(prefs.prosody) }
    var advanced by rememberSaveable { mutableStateOf(false) }

    // Mesin: "lokal" (di dalam HP) atau "f5" (GPU lewat Space Hugging Face).
    var engineMode by rememberSaveable { mutableStateOf(prefs.engineMode) }
    var f5Url by rememberSaveable { mutableStateOf(prefs.f5Url) }

    // progres job sintesis
    var jobId by remember { mutableStateOf("") }
    var synthJob by remember { mutableStateOf<Job?>(null) }
    var jobPercent by remember { mutableStateOf(0f) }
    var jobPhase by remember { mutableStateOf("") }
    var jobDone by remember { mutableStateOf(0) }
    var jobTotal by remember { mutableStateOf(0) }
    var jobElapsed by remember { mutableStateOf(0.0) }

    var treeUri by rememberSaveable { mutableStateOf(prefs.treeUri) }
    var folderLabel by rememberSaveable { mutableStateOf(prefs.folderLabel) }
    var deleteTarget by remember { mutableStateOf<HistoryItem?>(null) }

    fun setStatus(message: String, t: Tone = Tone.NEUTRAL) {
        status = message
        tone = t
    }

    /** Ganti mesin suara. Efek samping (nyalakan/memeriksa) diurus pemanggil. */
    fun pilihMode(mode: String) {
        if (mode == engineMode) return
        engineMode = mode
        prefs.engineMode = mode
        serverOk = null
    }

    /** Simpan alamat Space F5. false = alamat tidak valid. */
    fun simpanAlamatF5(): Boolean {
        val bersih = F5Client.rapikan(f5Url)
        if (bersih == null) {
            setStatus(
                "Alamat F5 tidak valid. Contoh: https://nama-space.hf.space",
                Tone.ERROR,
            )
            return false
        }
        f5Url = bersih
        prefs.f5Url = bersih
        return true
    }

    fun applyStoryPreset(id: String) {
        storyPreset = id
        when (id) {
            "natural_story" -> {
                emotion = "natural"; speed = 1.0f; expr = 0.65f
                pauseScale = 1.0f; naturalness = 0.85f
            }

            "emotional_story" -> {
                emotion = "sad"; speed = 0.98f; expr = 0.75f
                pauseScale = 1.10f; naturalness = 0.90f
            }

            "dramatic_story" -> {
                emotion = "dramatic"; speed = 0.98f; expr = 0.80f
                pauseScale = 1.10f; naturalness = 0.90f
            }

            "casual_conversation" -> {
                emotion = "happy"; speed = 1.04f; expr = 0.60f
                pauseScale = 0.80f; naturalness = 0.75f
            }
        }
    }

    suspend fun refreshHealth() {
        runCatching { client.health() }
            .onSuccess {
                serverOk = it.optBoolean("ok", false)
                referenceName = it.optString("reference").substringAfterLast('/')
                val limit = it.optInt("max_text_chars", 0)
                if (limit > 0) maxChars = limit
            }
            .onFailure { serverOk = false }
    }

    fun refreshHistory() {
        scope.launch {
            runCatching { client.history() }
                .onSuccess { items -> history = items.distinctBy { it.id } }
                .onFailure { setStatus("Riwayat gagal dimuat: ${friendlyError(it)}", Tone.ERROR) }
        }
    }

    fun releasePlayer() {
        runCatching { player?.release() }
        player = null
        playing = false
    }

    fun playFile(file: File, autoStart: Boolean = true) {
        runCatching {
            runCatching { player?.release() }
            val p = MediaPlayer()
            try {
                p.setDataSource(file.absolutePath)
                p.setOnCompletionListener {
                    playing = false
                    positionMs = durationMs
                }
                p.setOnErrorListener { _, _, _ ->
                    playing = false
                    setStatus("Pemutar audio mengalami error", Tone.ERROR)
                    true
                }
                p.prepare()
                if (autoStart) p.start()
            } catch (e: Exception) {
                p.release()
                throw e
            }
            player = p
            audioFile = file
            audioPath = file.absolutePath
            durationMs = p.duration.coerceAtLeast(0)
            positionMs = 0
            playing = autoStart
            setStatus(
                if (autoStart) "Memutar ${file.name}" else "Siap diputar: ${file.name}",
                Tone.OK,
            )
        }.onFailure { setStatus("Gagal memutar: ${it.message}", Tone.ERROR) }
    }

    fun togglePlay() {
        val p = player
        if (p == null) {
            val f = audioFile
            if (f != null) playFile(f) else setStatus("Belum ada audio", Tone.ERROR)
            return
        }
        if (p.isPlaying) {
            p.pause()
            playing = false
        } else {
            p.start()
            playing = true
        }
    }

    fun deleteItem(item: HistoryItem) {
        scope.launch {
            runCatching { client.deleteAudio(item.id) }
                .onSuccess {
                    history = history.filterNot { it.id == item.id }
                    File(audioDir, audioFileName(item.id, "wav")).delete()
                    File(audioDir, audioFileName(item.id, "mp3")).delete()
                    if (lastId == item.id) {
                        releasePlayer()
                        audioFile = null
                        audioPath = ""
                        lastId = ""
                        durationMs = 0
                        positionMs = 0
                    }
                    setStatus("Riwayat dihapus", Tone.OK)
                }
                .onFailure { setStatus("Gagal menghapus: ${friendlyError(it)}", Tone.ERROR) }
        }
    }

    suspend fun performSave(tree: Uri) {
        val f = audioFile
        if (f == null) {
            setStatus("Belum ada hasil untuk disimpan", Tone.ERROR)
            return
        }
        saving = true
        setStatus("Menyimpan audio…", Tone.BUSY)
        try {
            val id = lastId
            val src: File
            val name: String
            val mime: String
            if (id.isNotBlank()) {
                src = client.downloadAudioTo(id, "mp3", audioDir)
                name = src.name
                mime = "audio/mpeg"
            } else {
                src = f
                name = "laras-${System.currentTimeMillis()}.wav"
                mime = "audio/wav"
            }
            withContext(Dispatchers.IO) { writeToTree(context, tree, name, mime, src) }
            setStatus("Tersimpan: $name", Tone.OK)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            setStatus("Gagal simpan: ${friendlyError(e)}", Tone.ERROR)
        } finally {
            saving = false
        }
    }

    val pickFolder = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri == null) {
            setStatus("Folder tidak dipilih")
            return@rememberLauncherForActivityResult
        }
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        treeUri = uri.toString()
        folderLabel = treeLabel(context, uri)
        prefs.treeUri = treeUri
        prefs.folderLabel = folderLabel
        scope.launch { performSave(uri) }
    }

    fun saveCurrent() {
        val tree = treeUri
        // Izin folder bisa hilang (folder dihapus / izin dicabut); minta ulang bila begitu.
        if (tree.isBlank() || !hasTreePermission(context, Uri.parse(tree))) {
            setStatus("Pilih folder penyimpanan dulu")
            pickFolder.launch(null)
            return
        }
        scope.launch { performSave(Uri.parse(tree)) }
    }

    fun shareAudio() {
        val f = audioFile
        if (f == null) {
            setStatus("Belum ada audio untuk dibagikan", Tone.ERROR)
            return
        }
        val id = lastId
        scope.launch {
            saving = true
            try {
                val out = if (id.isNotBlank()) {
                    setStatus("Menyiapkan MP3…", Tone.BUSY)
                    client.downloadAudioTo(id, "mp3", audioDir)
                } else {
                    f
                }
                shareWithApps(context, out)
                setStatus("Pilih aplikasi untuk membagikan", Tone.OK)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setStatus("Gagal membagikan: ${friendlyError(e)}", Tone.ERROR)
            } finally {
                saving = false
            }
        }
    }

    /**
     * Pantau job di server sampai selesai. Gangguan koneksi sesaat (sinyal/Termux sibuk)
     * tidak langsung menggagalkan proses: dicoba ulang sampai [maxFailures] kali berturut-turut.
     * Versi lama menyerah pada kegagalan pertama padahal server masih bekerja.
     */
    suspend fun pollJob(jid: String, autoplay: Boolean, maxFailures: Int) {
        var failures = 0
        while (true) {
            delay(500)
            val st = try {
                client.jobStatus(jid).also { failures = 0 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.code == 404) {
                    prefs.activeJob = ""
                    setStatus(
                        "Job tidak ditemukan (mesin mungkin dimulai ulang). Cek Riwayat.",
                        Tone.ERROR,
                    )
                    return
                }
                throw e
            } catch (e: Exception) {
                failures++
                if (failures >= maxFailures) throw e
                setStatus("Mesin belum merespons, mencoba lagi ($failures)…", Tone.BUSY)
                continue
            }
            jobPercent = st.optDouble("percent", 0.0).toFloat().coerceIn(0f, 100f)
            jobPhase = st.optString("phase")
            jobDone = st.optInt("done")
            jobTotal = st.optInt("total")
            jobElapsed = st.optDouble("elapsed", 0.0)
            when (st.optString("state")) {
                "done" -> {
                    prefs.activeJob = ""
                    val id = st.optString("audio_id")
                    val dur = st.optString("duration")
                    if (id.isBlank()) {
                        setStatus("Server tidak mengembalikan audio_id", Tone.ERROR)
                        return
                    }
                    jobPercent = 100f
                    setStatus("Mengunduh hasil…", Tone.BUSY)
                    val f = client.downloadAudioTo(id, "wav", audioDir)
                    lastId = id
                    playFile(f, autoplay)
                    setStatus("Selesai: $dur detik · ${f.length() / 1024} KB", Tone.OK)
                    refreshHistory()
                    return
                }

                "error" -> {
                    prefs.activeJob = ""
                    setStatus("Gagal: ${st.optString("error")}", Tone.ERROR)
                    return
                }

                "cancelled" -> {
                    prefs.activeJob = ""
                    setStatus("Sintesis dibatalkan")
                    return
                }
            }
        }
    }

    fun runSynthesis(
        autoplay: Boolean = true,
        resumed: Boolean = false,
        begin: suspend () -> String,
    ) {
        synthJob?.cancel()
        synthJob = scope.launch {
            val me = coroutineContext[Job]
            busy = true
            synthesizing = true
            jobPercent = 0f
            jobPhase = "menunggu"
            jobDone = 0
            jobTotal = 0
            jobElapsed = 0.0
            setStatus(
                if (resumed) "Melanjutkan pemantauan sintesis…" else "Memulai sintesis…",
                Tone.BUSY,
            )
            try {
                val jid = begin()
                jobId = jid
                prefs.activeJob = jid
                pollJob(jid, autoplay, if (resumed) 3 else 30)
            } catch (e: CancellationException) {
                setStatus("Sintesis dibatalkan")
                throw e
            } catch (e: Exception) {
                if (resumed) prefs.activeJob = ""
                setStatus("Gagal: ${friendlyError(e)}", Tone.ERROR)
            } finally {
                // Hanya reset kalau job ini masih yang "aktif". Tanpa pengecekan, job lama yang
                // baru selesai dibatalkan bisa menimpa status job baru. activeJob di prefs sengaja
                // TIDAK dihapus di sini: kalau dibatalkan karena layar dibuat ulang / aplikasi
                // ditutup, job di server tetap bisa dilanjutkan saat aplikasi dibuka lagi.
                if (synthJob === me) {
                    busy = false
                    synthesizing = false
                    jobId = ""
                    synthJob = null
                }
            }
        }
    }

    fun cancelGenerate() {
        val jid = jobId.ifBlank { prefs.activeJob }
        prefs.activeJob = ""
        if (jid.isNotBlank()) {
            scope.launch { runCatching { client.cancelJob(jid) } }
        }
        synthJob?.cancel()
        setStatus("Membatalkan sintesis…", Tone.BUSY)
    }

    fun generate(input: String, takesCount: Int) {
        if (input.isBlank()) {
            setStatus("Teks masih kosong", Tone.ERROR)
            return
        }
        if (input.length > maxChars) {
            setStatus(
                "Teks ${fmtInt(input.length)} karakter — batas aman ${fmtInt(maxChars)}",
                Tone.ERROR,
            )
            return
        }
        // Kalau masih ada job lama, hentikan juga di server supaya tidak ada
        // dua job berjalan yang masing-masing menyimpan berkas.
        val old = jobId.ifBlank { prefs.activeJob }
        if (old.isNotBlank()) {
            prefs.activeJob = ""
            scope.launch { runCatching { client.cancelJob(old) } }
        }
        runSynthesis {
            client.startJob(
                TtsParams(
                    text = input,
                    takes = takesCount,
                    emotion = emotion,
                    speed = speed,
                    expressiveness = expr,
                    pauseScale = pauseScale,
                    naturalness = naturalness,
                    prosody = prosody,
                    storyPreset = storyPreset,
                    contextPauses = contextPauses,
                    intonation = intonation,
                    audioPreset = audioPreset,
                )
            )
        }
    }

    /**
     * Mesin suara ikut di dalam aplikasi, jadi tidak ada alamat yang perlu diisi.
     * Tombol ini hanya mematikan lalu menyalakan ulang mesin kalau ia berhenti
     * (mis. dimatikan sistem karena memori).
     */
    fun ujiMesin() {
        val f5 = engineMode == "f5"
        if (f5 && !simpanAlamatF5()) return
        scope.launch {
            setStatus(
                if (f5) "Menguji F5 di GPU… bisa 1–2 menit karena antrean."
                else "Menguji mesin…",
                Tone.BUSY,
            )
            try {
                val durasi = client.ujiMesin()
                serverOk = true
                setStatus(
                    (if (f5) "F5 sehat" else "Mesin sehat") + " · audio uji $durasi detik",
                    Tone.OK,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setStatus("Uji gagal: ${friendlyError(e)}", Tone.ERROR)
            }
        }
    }

    fun nyalakanUlangMesin() {
        scope.launch {
            serverOk = null
            setStatus("Menyalakan mesin suara…", Tone.BUSY)
            try {
                withContext(Dispatchers.IO) {
                    EngineProcess.hentikan()
                    delay(300)
                    EngineProcess.pastikanHidup(context)
                }
                refreshHealth()
                refreshHistory()
                setStatus("Mesin siap", Tone.OK)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setStatus("Mesin gagal dinyalakan: ${friendlyError(e)}", Tone.ERROR)
            }
        }
    }

    val pickReference = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            uploading = true
            setStatus("Mengunggah rekaman referensi…", Tone.BUSY)
            try {
                val name = displayName(context, uri) ?: "referensi.wav"
                val mime = context.contentResolver.getType(uri) ?: "audio/mpeg"
                // Dibaca dengan batas ukuran supaya berkas besar tidak menghabiskan memori.
                val bytes = withContext(Dispatchers.IO) {
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error("Berkas tidak bisa dibuka")
                    input.use { readLimited(it, MAX_REFERENCE_BYTES) }
                }
                val info = client.uploadReference(bytes, name, mime)
                setStatus(
                    "Referensi diganti (${info.optString("duration_seconds")} detik)",
                    Tone.OK,
                )
                refreshHealth()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setStatus("Gagal ganti referensi: ${friendlyError(e)}", Tone.ERROR)
            } finally {
                uploading = false
            }
        }
    }

    // Simpan draf naskah (ditunda 0,6 dtk supaya tidak menulis disk tiap ketukan).
    LaunchedEffect(text) {
        delay(600)
        prefs.text = text
    }

    LaunchedEffect(
        takes, emotion, audioPreset, storyPreset, speed, expr,
        pauseScale, naturalness, contextPauses, intonation, prosody,
    ) {
        prefs.takes = takes
        prefs.emotion = emotion
        prefs.audioPreset = audioPreset
        prefs.storyPreset = storyPreset
        prefs.speed = speed
        prefs.expr = expr
        prefs.pauseScale = pauseScale
        prefs.naturalness = naturalness
        prefs.contextPauses = contextPauses
        prefs.intonation = intonation
        prefs.prosody = prosody
    }

    LaunchedEffect(Unit) {
        if (audioFile == null && audioPath.isNotBlank()) {
            val f = File(audioPath)
            if (f.exists() && f.absolutePath.startsWith(audioDir.absolutePath)) audioFile = f
        }
        if (treeUri.isNotBlank()) {
            val uri = Uri.parse(treeUri)
            if (!hasTreePermission(context, uri)) {
                // Izin sudah tidak berlaku (mis. dicabut atau dipulihkan dari perangkat lain).
                treeUri = ""
                folderLabel = ""
                prefs.treeUri = ""
                prefs.folderLabel = ""
            } else if (folderLabel.isBlank()) {
                folderLabel = treeLabel(context, uri)
            }
        }
        withContext(Dispatchers.IO) {
            pruneAudioCache(context, audioDir, keep = 8, protect = audioPath)
        }
        refreshHealth()
        refreshHistory()

        // Lanjutkan pemantauan job yang tertinggal (aplikasi ditutup / layar dibuat ulang
        // saat sintesis panjang masih berjalan di server).
        val saved = prefs.activeJob
        if (saved.isNotBlank() && synthJob == null) {
            runSynthesis(autoplay = false, resumed = true) { saved }
        }
    }

    // Status server diperiksa ulang setiap aplikasi kembali ke layar depan,
    // jadi tidak perlu menekan "Cek" setelah menyalakan server di Termux.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        scope.launch { refreshHealth() }
    }

    // Selama diputar, posisi diperbarui tiap 180 ms.
    LaunchedEffect(player, playing) {
        val p = player ?: return@LaunchedEffect
        if (!playing) return@LaunchedEffect
        while (true) {
            positionMs = runCatching { p.currentPosition }.getOrDefault(0)
            if (!runCatching { p.isPlaying }.getOrDefault(false)) {
                playing = false
                break
            }
            delay(180)
        }
    }

    DisposableEffect(Unit) { onDispose { player?.release() } }

    val bgStart = MaterialTheme.colorScheme.background
    val bgEnd = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(bgStart, bgStart, bgEnd)))
            // Edge-to-edge (SDK 35) mematikan adjustResize: tanpa ini keyboard menutupi
            // kolom teks dan tombol Generate.
            .imePadding()
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                BottomBar(
                    busy = busy,
                    synthesizing = synthesizing,
                    hasAudio = audioFile != null,
                    playing = playing,
                    canGenerate = text.isNotBlank() && text.length <= maxChars && !uploading,
                    summary = buildString {
                        append("1 hasil audio")
                        if (takes > 1) append(" · $takes percobaan")
                        append(" · ")
                        append(emotions.firstOrNull { it.first == emotion }?.second ?: emotion)
                        append(" · ")
                        append(audioPresets.firstOrNull { it.first == audioPreset }?.second ?: audioPreset)
                        append(" · ≈ ")
                        append(clock(estimatedSeconds(text.length)))
                    },
                    onPlayToggle = ::togglePlay,
                    onGenerate = { generate(text, takes) },
                    onCancel = ::cancelGenerate,
                )
            },
        ) { inner ->
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = inner.calculateTopPadding() + 10.dp,
                    bottom = inner.calculateBottomPadding() + 8.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                item {
                    HeaderCard(
                        serverOk = serverOk,
                        referenceName = referenceName,
                        f5 = engineMode == "f5",
                    )
                }

                item {
                    if (synthesizing) {
                        ProgressStrip(
                            percent = jobPercent,
                            phase = jobPhase,
                            done = jobDone,
                            total = jobTotal,
                            elapsed = jobElapsed,
                            onCancel = ::cancelGenerate,
                        )
                    } else {
                        StatusStrip(
                            status = status,
                            tone = tone,
                            onCheckServer = {
                                if (engineMode == "f5") {
                                    setStatus("Memeriksa F5…", Tone.BUSY)
                                    scope.launch { refreshHealth() }
                                } else {
                                    nyalakanUlangMesin()
                                }
                            },
                        )
                    }
                }

                item {
                    val overLimit = text.length > maxChars
                    val wordCount = if (text.isBlank()) 0 else WORD_SPLIT.split(text.trim()).size
                    SectionCard {
                        SectionHeader(
                            "Teks",
                            subtitle = if (engineMode == "f5")
                                "Maks ${fmtInt(maxChars)} karakter per proses (kuota GPU)"
                            else "Bebas panjang, cukup untuk naskah video",
                        )
                        OutlinedTextField(
                            value = text,
                            onValueChange = { if (it.length <= 100_000) text = it },
                            placeholder = { Text("Tulis atau tempel naskah di sini…") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 5,
                            maxLines = 12,
                            shape = RoundedCornerShape(18.dp),
                            supportingText = {
                                Column {
                                    Row(modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            "${fmtInt(text.length)}/${fmtInt(maxChars)} karakter",
                                            color = if (overLimit) MaterialTheme.colorScheme.error
                                            else Color.Unspecified,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (text.isNotEmpty()) {
                                            Text(
                                                "Bersihkan",
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.clickable { text = "" },
                                            )
                                        }
                                    }
                                    if (text.isNotBlank()) {
                                        Text(
                                            buildString {
                                                append("≈ ${clock(estimatedSeconds(text.length))} audio")
                                                append(" · ${fmtInt(wordCount)} kata")
                                                if (text.length > 2000) {
                                                    append(" · proses bisa beberapa menit")
                                                }
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (overLimit) MaterialTheme.colorScheme.error
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (overLimit) {
                                        Text(
                                            "Kurangi ${fmtInt(text.length - maxChars)} karakter dulu, " +
                                                "server menolak di atas ${fmtInt(maxChars)}.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                                focusedContainerColor = MaterialTheme.colorScheme.surface,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                            ),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Contoh",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            samples.forEach { (label, sample) ->
                                OptionChip(
                                    label = label,
                                    selected = false,
                                    onClick = { text = sample },
                                )
                            }
                        }
                    }
                }

                item {
                    SectionCard {
                        SectionHeader(
                            title = "Gaya suara",
                            subtitle = "Preset narasi mengisi gaya sekaligus pengaturan",
                            trailing = {
                                TextButton(
                                    onClick = {
                                        val label = emotions.firstOrNull { it.first == emotion }?.second ?: emotion
                                        generate("Halo, ini contoh suara saya dengan gaya $label.", 1)
                                    },
                                    enabled = !busy && !uploading,
                                ) { Text("Pratinjau") }
                            },
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(storyPresets) { (id, label) ->
                                OptionChip(
                                    label = label,
                                    selected = storyPreset == id,
                                    onClick = {
                                        if (storyPreset == id) storyPreset = ""
                                        else applyStoryPreset(id)
                                    },
                                )
                            }
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(emotions) { (id, label) ->
                                OptionChip(
                                    label = label,
                                    selected = emotion == id,
                                    onClick = {
                                        emotion = id
                                        storyPreset = ""
                                    },
                                )
                            }
                        }
                    }
                }

                item {
                    SectionCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { advanced = !advanced },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Pengaturan lanjutan", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Kecepatan, ekspresi, jeda, prosodi",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val rotation by animateFloatAsState(
                                targetValue = if (advanced) 180f else 0f,
                                label = "chevron",
                            )
                            Chevron(modifier = Modifier.rotate(rotation))
                        }

                        AnimatedVisibility(visible = advanced) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                SliderRow(
                                    label = "Percobaan internal",
                                    valueLabel = if (takes > 1) "2×" else "1×",
                                    value = takes.toFloat(),
                                    valueRange = 1f..2f,
                                    steps = 0,
                                    onValueChange = {
                                        takes = if (it < 1.5f) 1 else 2
                                    },
                                )
                                Text(
                                    "Hasil tetap 1 berkas audio. Angka ini hanya berapa kali " +
                                        "engine mencoba lalu memilih hasil terbaik — bukan jumlah audio.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                SliderRow(
                                    label = "Kecepatan",
                                    valueLabel = "%.2f×".format(speed),
                                    value = speed,
                                    valueRange = 0.7f..1.3f,
                                    onValueChange = { speed = it },
                                )
                                SliderRow(
                                    label = "Intensitas ekspresi",
                                    valueLabel = "%.2f".format(expr),
                                    value = expr,
                                    valueRange = 0f..1f,
                                    onValueChange = { expr = it },
                                )
                                SliderRow(
                                    label = "Durasi jeda",
                                    valueLabel = "%.2f×".format(pauseScale),
                                    value = pauseScale,
                                    valueRange = 0.5f..2f,
                                    onValueChange = { pauseScale = it },
                                )
                                SliderRow(
                                    label = "Kealamian",
                                    valueLabel = "%.2f".format(naturalness),
                                    value = naturalness,
                                    valueRange = 0f..1f,
                                    onValueChange = { naturalness = it },
                                )

                                Spacer(Modifier.height(2.dp))
                                SwitchRow(
                                    title = "Prosodi ekspresif",
                                    description = if (prosody) "Jeda kontekstual + intonasi tanya aktif"
                                    else "Satu lintasan engine — paling natural",
                                    checked = prosody,
                                    onCheckedChange = { prosody = it },
                                )
                                if (prosody) {
                                    SwitchRow(
                                        title = "Jeda sadar konteks",
                                        checked = contextPauses,
                                        onCheckedChange = { contextPauses = it },
                                    )
                                    SwitchRow(
                                        title = "Intonasi tanya",
                                        checked = intonation,
                                        onCheckedChange = { intonation = it },
                                    )
                                }

                                Text(
                                    "Kejernihan suara",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(audioPresets) { (id, label) ->
                                        OptionChip(
                                            label = label,
                                            selected = audioPreset == id,
                                            onClick = { audioPreset = id },
                                        )
                                    }
                                }

                                TextButton(
                                    onClick = {
                                        audioPreset = "natural"
                                        speed = 1.0f; expr = 0.65f; pauseScale = 1.0f
                                        naturalness = 0.85f; contextPauses = true; intonation = true
                                        prosody = false
                                        applyStoryPreset("natural_story")
                                        setStatus("Pengaturan dikembalikan ke default")
                                    },
                                    enabled = !busy,
                                ) { Text("Reset pengaturan") }
                            }
                        }
                    }
                }

                val file = audioFile
                if (file != null) {
                    item {
                        SectionCard {
                            SectionHeader(
                                "Hasil terakhir",
                                subtitle = "${file.name} · ${formatMs(durationMs)}",
                            )
                            Slider(
                                value = positionMs.toFloat().coerceIn(0f, max(1, durationMs).toFloat()),
                                onValueChange = { v ->
                                    positionMs = v.toInt()
                                    player?.seekTo(v.toInt())
                                },
                                valueRange = 0f..max(1, durationMs).toFloat(),
                            )
                            Row {
                                Text(
                                    formatMs(positionMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    formatMs(durationMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RoundButton(
                                    icon = if (playing) Transport.PAUSE else Transport.PLAY,
                                    filled = true,
                                    contentDescription = if (playing) "Jeda" else "Putar",
                                    onClick = ::togglePlay,
                                )
                                RoundButton(
                                    icon = Transport.STOP,
                                    contentDescription = "Hentikan",
                                    onClick = {
                                        player?.stop()
                                        releasePlayer()
                                        positionMs = 0
                                        setStatus("Dihentikan")
                                    },
                                )
                                Spacer(Modifier.weight(1f))
                                OptionChip(
                                    label = "Bagikan",
                                    selected = false,
                                    onClick = { if (!saving) shareAudio() },
                                )
                                OptionChip(
                                    label = if (saving) "Menyimpan…" else "Simpan",
                                    selected = true,
                                    onClick = { if (!saving) saveCurrent() },
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Folder: " + folderLabel.ifBlank { "belum dipilih" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                TextButton(
                                    onClick = { pickFolder.launch(null) },
                                    enabled = !saving,
                                ) { Text("Ganti folder") }
                            }
                        }
                    }
                }

                if (engineMode != "f5") item {
                    SectionCard {
                        SectionHeader(
                            title = "Rekaman referensi",
                            subtitle = if (referenceName.isBlank()) "Belum terbaca"
                            else "Aktif: $referenceName",
                        )
                        Text(
                            "Ganti sampel suara dengan rekaman WAV/MP3 milikmu sendiri. " +
                                "Model dan identitas suara tidak berubah.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            onClick = { pickReference.launch(arrayOf("audio/*")) },
                            enabled = !busy && !uploading,
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                if (uploading) "Mengunggah…" else "Pilih rekaman referensi",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.padding(vertical = 14.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                    }
                }

                item {
                    SectionCard {
                        SectionHeader(
                            title = "Mesin suara",
                            subtitle = if (engineMode == "f5") "F5 di GPU · perlu internet"
                            else "Di dalam aplikasi · tanpa internet",
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OptionChip(
                                label = "Di HP (offline)",
                                selected = engineMode != "f5",
                                onClick = {
                                    if (engineMode == "f5") {
                                        pilihMode("lokal")
                                        nyalakanUlangMesin()
                                    }
                                },
                            )
                            OptionChip(
                                label = "F5 di GPU",
                                selected = engineMode == "f5",
                                onClick = {
                                    if (engineMode != "f5") {
                                        pilihMode("f5")
                                        setStatus(
                                            "Mode F5 aktif. Tempel alamat Space, lalu tekan Uji.",
                                            Tone.NEUTRAL,
                                        )
                                        scope.launch { refreshHealth() }
                                    }
                                },
                            )
                        }

                        if (engineMode == "f5") {
                            Text(
                                "F5 terlalu berat untuk HP ini, jadi suara dibuat di server " +
                                    "GPU (Hugging Face Space). Suara mengikuti server, rekaman " +
                                    "di HP tidak dipakai.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = f5Url,
                                onValueChange = { f5Url = it },
                                label = { Text("Alamat Space F5") },
                                placeholder = { Text("https://nama-space.hf.space") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Done,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    when (serverOk) {
                                        true -> "F5 terjangkau"
                                        false -> "F5 belum merespons"
                                        null -> "Memeriksa…"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = {
                                        if (simpanAlamatF5()) {
                                            setStatus("Alamat F5 disimpan", Tone.OK)
                                            scope.launch { refreshHealth() }
                                        }
                                    },
                                ) { Text("Simpan") }
                                TextButton(
                                    onClick = { ujiMesin() },
                                    enabled = !busy && !uploading && !synthesizing,
                                ) { Text("Uji") }
                            }
                        } else {
                            Text(
                                "Model 164 MB tersimpan di penyimpanan aplikasi. Tidak ada " +
                                    "server luar, tidak butuh Termux, dan setelah unduhan " +
                                    "pertama aplikasi bisa dipakai sepenuhnya luring.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    when (serverOk) {
                                        true -> "Mesin menyala" +
                                            if (EngineProcess.portAktif != 0) " · port ${EngineProcess.portAktif}" else ""
                                        false -> "Mesin berhenti"
                                        null -> "Memeriksa…"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { ujiMesin() },
                                    enabled = !busy && !uploading && !synthesizing,
                                ) { Text("Uji") }
                                TextButton(
                                    onClick = { nyalakanUlangMesin() },
                                    enabled = !busy && !uploading,
                                ) { Text("Nyalakan ulang") }
                            }
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Riwayat",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { refreshHistory() },
                            enabled = !busy,
                        ) { Text("Muat ulang") }
                    }
                }

                if (history.isEmpty()) {
                    item {
                        Text(
                            "Belum ada riwayat. Hasil sintesis akan muncul di sini.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                    }
                }

                items(history, key = { it.id }) { item ->
                    SectionCard {
                        Text(
                            item.text,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                buildString {
                                    append(item.duration?.let { "$it s" } ?: "-")
                                    item.created?.let { append(" · ${it.take(16).replace('T', ' ')}") }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TapText(
                                text = "Hapus",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                                onClick = { deleteTarget = item },
                            )
                            Surface(
                                onClick = {
                                    scope.launch {
                                        runCatching {
                                            val f = client.downloadAudioTo(item.id, "wav", audioDir)
                                            lastId = item.id
                                            playFile(f)
                                        }.onFailure { setStatus("Gagal: ${friendlyError(it)}", Tone.ERROR) }
                                    }
                                },
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    TransportIcon(kind = Transport.PLAY, size = 12.dp)
                                    Text("Putar", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }

        val target = deleteTarget
        if (target != null) {
            AlertDialog(
                onDismissRequest = { deleteTarget = null },
                title = { Text("Hapus riwayat?") },
                text = {
                    Text(
                        "Berkas audio dan catatannya akan dihapus dari server.\n\n" +
                            "\"${target.text.take(90)}\"",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            deleteTarget = null
                            deleteItem(target)
                        },
                    ) {
                        Text("Hapus", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { deleteTarget = null }) { Text("Batal") }
                },
            )
        }
    }
}

@Composable
private fun HeaderCard(serverOk: Boolean?, referenceName: String, f5: Boolean = false) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(30.dp))
            .background(Brush.linearGradient(LarasGradient))
            .padding(22.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppMark()
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Laras TTS",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                    )
                    Text(
                        if (f5) "F5 di GPU · lewat internet" else "Suara lokal · tanpa cloud",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.82f),
                    )
                }
                val (label, tone) = when (serverOk) {
                    true -> "Siap" to Tone.OK
                    false -> "Mati" to Tone.ERROR
                    null -> "Memeriksa" to Tone.BUSY
                }
                StatusPill(text = label, tone = tone)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Ubah teks jadi suara.",
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                )
                Text(
                    if (f5) "F5-TTS di server GPU · suara mengikuti server"
                    else if (referenceName.isBlank()) "Model berjalan sepenuhnya di perangkat ini."
                    else "Referensi suara: $referenceName",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ProgressStrip(
    percent: Float,
    phase: String,
    done: Int,
    total: Int,
    elapsed: Double,
    onCancel: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Menyintesis suara",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${percent.toInt()}%",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.primary,
                )
            }
            LinearProgressIndicator(
                progress = { (percent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(50)),
                color = colors.primary,
                trackColor = colors.surfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    buildString {
                        if (phase.isNotBlank()) append(phase)
                        if (total > 0) append(" · $done/$total bagian")
                        if (elapsed > 0) append(" · ${elapsed.toInt()} detik")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TapText(
                    text = "Batal",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.error,
                    onClick = onCancel,
                )
            }
        }
    }
}

@Composable
private fun StatusStrip(
    status: String,
    tone: Tone,
    onCheckServer: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surface.copy(alpha = 0.9f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val dot = when (tone) {
                Tone.OK -> Color(0xFF2BB673)
                Tone.ERROR -> colors.error
                Tone.BUSY -> Color(0xFFF0A63C)
                Tone.NEUTRAL -> colors.onSurfaceVariant
            }
            Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dot))
            Text(
                text = status,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurface,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (tone == Tone.ERROR) {
                TapText(
                    text = "Ulangi",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.primary,
                    onClick = onCheckServer,
                )
            }
        }
    }
}

@Composable
private fun BottomBar(
    busy: Boolean,
    synthesizing: Boolean,
    hasAudio: Boolean,
    playing: Boolean,
    canGenerate: Boolean,
    summary: String,
    onPlayToggle: () -> Unit,
    onGenerate: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surface,
        shadowElevation = 18.dp,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (synthesizing) {
                    Surface(
                        onClick = onCancel,
                        shape = RoundedCornerShape(20.dp),
                        color = colors.errorContainer,
                        contentColor = colors.onErrorContainer,
                        modifier = Modifier.height(58.dp),
                    ) {
                        Box(
                            modifier = Modifier.height(58.dp).padding(horizontal = 20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Batal", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    GradientButton(
                        text = "Menyintesis…",
                        loading = true,
                        enabled = false,
                        modifier = Modifier.weight(1f),
                        onClick = {},
                    )
                } else {
                    RoundButton(
                        icon = Transport.PLAY,
                        enabled = hasAudio,
                        contentDescription = "Putar audio terakhir",
                        onClick = onPlayToggle,
                    )
                    GradientButton(
                        text = "Generate suara",
                        enabled = canGenerate,
                        modifier = Modifier.weight(1f),
                        onClick = onGenerate,
                    )
                }
            }
            Text(
                if (synthesizing) "Tekan Batal untuk menghentikan proses"
                else summary,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 8.dp),
            )
        }
    }
}

@Composable
private fun AppMark(size: Dp = 42.dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(size / 3f))
            .background(Color.White.copy(alpha = 0.18f)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 0.56f)) {
            val bars = listOf(0.42f, 0.72f, 1f, 0.66f, 0.38f)
            val step = this.size.width / 5.4f
            val barWidth = step * 0.52f
            bars.forEachIndexed { index, fraction ->
                val h = this.size.height * fraction
                val x = index * step + (step - barWidth) / 2f
                val y = (this.size.height - h) / 2f
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(x, y),
                    size = Size(barWidth, h),
                    cornerRadius = CornerRadius(barWidth / 2f),
                )
            }
        }
    }
}

@Composable
private fun Chevron(modifier: Modifier = Modifier) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier = modifier.size(18.dp)) {
        val w = size.width
        val h = size.height
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.2f, h * 0.36f)
            lineTo(w * 0.5f, h * 0.66f)
            lineTo(w * 0.8f, h * 0.36f)
        }
        drawPath(
            path = path,
            color = tint,
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 2.dp.toPx(),
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                join = androidx.compose.ui.graphics.StrokeJoin.Round,
            ),
        )
    }
}

private val WORD_SPLIT = Regex("\\s+")

private fun fmtInt(n: Int): String = "%,d".format(n)

/** Perkiraan durasi audio dari hasil ukur: ±18 karakter per detik. */
private fun estimatedSeconds(chars: Int): Int = (chars / 18).coerceAtLeast(1)

private fun clock(seconds: Int): String {
    val total = seconds.coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

private fun formatMs(ms: Int): String = clock(ms / 1000)

/** Tulis berkas ke folder yang dipilih pengguna lewat Storage Access Framework (streaming). */
private fun writeToTree(context: Context, tree: Uri, name: String, mime: String, src: File) {
    val resolver = context.contentResolver
    val parent = DocumentsContract.buildDocumentUriUsingTree(
        tree,
        DocumentsContract.getTreeDocumentId(tree),
    )
    val doc = DocumentsContract.createDocument(resolver, parent, mime, name)
        ?: error("Folder menolak berkas baru")
    val out = resolver.openOutputStream(doc) ?: error("Tidak bisa menulis ke folder")
    out.use { o -> src.inputStream().use { it.copyTo(o) } }
}

private const val MAX_REFERENCE_BYTES = 25 * 1024 * 1024

private fun readLimited(input: InputStream, max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    var total = 0
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > max) error("Berkas referensi terlalu besar (maks ${max / 1024 / 1024} MB)")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

private fun displayName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME),
        null,
        null,
        null,
    )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
}.getOrNull()

private fun hasTreePermission(context: Context, tree: Uri): Boolean =
    context.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission }

/** Pesan galat yang bisa dipahami pengguna (bukan "Failed to connect to /127.0.0.1:8080"). */
private fun friendlyError(e: Throwable): String = when (e) {
    is ConnectException ->
        "Mesin suara tidak merespons. Buka Pengaturan lalu tekan “Nyalakan ulang”."

    is UnknownHostException -> "Jaringan tidak tersedia."
    is InterruptedIOException -> "Mesin tidak merespons (timeout)."
    is JSONException -> "Jawaban mesin tidak valid."
    else -> e.message ?: e.javaClass.simpleName
}

/** Bersihkan cache audio: simpan [keep] berkas terbaru + yang sedang dipakai, buang sisanya. */
private fun pruneAudioCache(context: Context, dir: File, keep: Int, protect: String) {
    // Sisa cache versi lama (berkas langsung di cacheDir) dan unduhan setengah jadi.
    context.cacheDir.listFiles()?.forEach { f ->
        if (f.isFile && (f.name.startsWith("tts-") || f.name.endsWith(".mp3"))) f.delete()
    }
    val files = dir.listFiles()?.filter { it.isFile } ?: return
    files.filter { it.name.endsWith(".part") }.forEach { it.delete() }
    files.filter { !it.name.endsWith(".part") }
        .sortedByDescending { it.lastModified() }
        .drop(keep)
        .forEach { if (it.absolutePath != protect) it.delete() }
}

private fun treeLabel(context: Context, tree: Uri): String {
    val doc = DocumentsContract.buildDocumentUriUsingTree(
        tree,
        DocumentsContract.getTreeDocumentId(tree),
    )
    return runCatching {
        context.contentResolver.query(
            doc,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: tree.lastPathSegment?.substringAfterLast('/') ?: "folder"
}

private fun shareWithApps(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val mime = if (file.extension.equals("mp3", true)) "audio/mpeg" else "audio/wav"
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(
        Intent.createChooser(send, "Bagikan audio").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}
