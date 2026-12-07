package id.laras.tts

import android.content.Context

const val DEFAULT_TEXT = "Halo, apa kabar?"

/**
 * Penyimpanan permanen (SharedPreferences). `rememberSaveable` saja hanya selamat dari
 * rotasi layar / proses dimatikan sistem; kalau aplikasi di-swipe atau ditutup, naskah
 * panjang, pengaturan, dan folder simpan ikut hilang. Kelas ini menutup celah itu.
 */
class Prefs(context: Context) {
    private val sp = context.applicationContext
        .getSharedPreferences("laras", Context.MODE_PRIVATE)

    private fun str(key: String, def: String) = sp.getString(key, def) ?: def

    var text: String
        get() = str("text", DEFAULT_TEXT)
        set(v) = sp.edit().putString("text", v).apply()

    var serverUrl: String
        get() = str("server_url", DEFAULT_SERVER_URL)
        set(v) = sp.edit().putString("server_url", v).apply()

    /** "lokal" = mesin di dalam HP, "f5" = F5-TTS di GPU lewat Space. */
    var engineMode: String
        get() = str("engine_mode", "lokal")
        set(v) = sp.edit().putString("engine_mode", v).apply()

    /** Alamat Space F5, mis. https://nama-space.hf.space */
    var f5Url: String
        get() = str("f5_url", "")
        set(v) = sp.edit().putString("f5_url", v).apply()

    var treeUri: String
        get() = str("tree_uri", "")
        set(v) = sp.edit().putString("tree_uri", v).apply()

    var folderLabel: String
        get() = str("folder_label", "")
        set(v) = sp.edit().putString("folder_label", v).apply()

    /** Id job sintesis yang masih berjalan; dipakai untuk melanjutkan pemantauan. */
    var activeJob: String
        get() = str("active_job", "")
        set(v) = sp.edit().putString("active_job", v).apply()

    var takes: Int
        get() = sp.getInt("takes", 1)
        set(v) = sp.edit().putInt("takes", v).apply()

    var emotion: String
        get() = str("emotion", "natural")
        set(v) = sp.edit().putString("emotion", v).apply()

    var audioPreset: String
        get() = str("audio_preset", "natural")
        set(v) = sp.edit().putString("audio_preset", v).apply()

    var storyPreset: String
        get() = str("story_preset", "natural_story")
        set(v) = sp.edit().putString("story_preset", v).apply()

    var speed: Float
        get() = sp.getFloat("speed", 1.0f)
        set(v) = sp.edit().putFloat("speed", v).apply()

    var expr: Float
        get() = sp.getFloat("expr", 0.65f)
        set(v) = sp.edit().putFloat("expr", v).apply()

    var pauseScale: Float
        get() = sp.getFloat("pause_scale", 1.0f)
        set(v) = sp.edit().putFloat("pause_scale", v).apply()

    var naturalness: Float
        get() = sp.getFloat("naturalness", 0.85f)
        set(v) = sp.edit().putFloat("naturalness", v).apply()

    var contextPauses: Boolean
        get() = sp.getBoolean("context_pauses", true)
        set(v) = sp.edit().putBoolean("context_pauses", v).apply()

    var intonation: Boolean
        get() = sp.getBoolean("intonation", true)
        set(v) = sp.edit().putBoolean("intonation", v).apply()

    var prosody: Boolean
        get() = sp.getBoolean("prosody", false)
        set(v) = sp.edit().putBoolean("prosody", v).apply()
}
