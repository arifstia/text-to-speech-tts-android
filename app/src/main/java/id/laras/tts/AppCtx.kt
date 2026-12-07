package id.laras.tts

import android.content.Context

/** Konteks aplikasi untuk lapisan yang tidak menerima Context lewat constructor. */
object AppCtx {
    @Volatile
    lateinit var context: Context
        private set

    fun pasang(ctx: Context) {
        if (!::context.isInitialized) context = ctx.applicationContext
    }
}
