package com.example.walker

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Журнал для диагностики: пишет в файл, хранит последние строки в памяти. */
object Diag {
    private var file: File? = null
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US)
    private const val MAX_BYTES = 512_000L
    val recent = MutableStateFlow<List<String>>(emptyList())

    @Synchronized
    fun init(ctx: Context) {
        if (file != null) return
        val f = File(ctx.filesDir, "gps_log.txt")
        file = f
        if (f.exists()) recent.value = f.readLines().takeLast(300)
    }

    @Synchronized
    fun log(tag: String, msg: String) {
        val f = file ?: return
        val line = "${fmt.format(Date())} $tag $msg"
        try {
            if (f.length() > MAX_BYTES) f.writeText(f.readLines().takeLast(3000).joinToString("\n") + "\n")
            f.appendText(line + "\n")
        } catch (e: IOException) { }
        recent.value = (recent.value + line).takeLast(300)
    }

    @Synchronized
    fun clear() {
        try { file?.writeText("") } catch (e: IOException) { }
        recent.value = emptyList()
    }

    @Synchronized
    fun exportTo(ctx: Context, uri: Uri) {
        val f = file ?: return
        ctx.contentResolver.openOutputStream(uri, "wt")?.use { o -> f.inputStream().use { it.copyTo(o) } }
    }
}

/** Помнит, шла ли прогулка, чтобы заметить, что систему её прервала. */
object WalkState {
    private fun p(ctx: Context) = ctx.applicationContext.getSharedPreferences("walk", Context.MODE_PRIVATE)
    private var lastWrite = 0L

    fun onStart(ctx: Context) {
        val sp = p(ctx)
        if (sp.getBoolean("active", false)) {
            sp.edit().putLong("interrupted_at", sp.getLong("last_fix", System.currentTimeMillis())).apply()
        }
        sp.edit().putBoolean("active", true).apply()
    }

    fun onStop(ctx: Context) { p(ctx).edit().putBoolean("active", false).apply() }

    fun onFix(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - lastWrite < 10_000) return
        lastWrite = now
        p(ctx).edit().putLong("last_fix", now).apply()
    }

    fun checkOnLaunch(ctx: Context, tracking: Boolean) {
        val sp = p(ctx)
        if (!tracking && sp.getBoolean("active", false)) {
            sp.edit().putLong("interrupted_at", sp.getLong("last_fix", System.currentTimeMillis())).putBoolean("active", false).apply()
        }
    }

    fun interruptedAt(ctx: Context): Long = p(ctx).getLong("interrupted_at", 0L)
    fun dismissInterrupted(ctx: Context) { p(ctx).edit().putLong("interrupted_at", 0L).apply() }
}
