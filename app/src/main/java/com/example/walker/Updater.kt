package com.example.walker

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(val tag: String, val notes: String, val url: String)

object Version {
    /**
     * Стадия важнее номера: любая alpha < любой beta < любого релиза.
     * code = stage*100_000_000 + major*100_000 + minor*100 + patch
     * stage: alpha=1, beta=2, релиз (без суффикса)=3. Теги: v1.18, v1.18.1, v1.0-beta, v1.2.0-alpha.
     */
    fun code(tag: String): Long? {
        val v = tag.trim().removePrefix("v")
        val core = v.substringBefore('-')
        val suffix = if (v.contains('-')) v.substringAfter('-').substringBefore('.') else ""
        val stage = when (suffix) { "alpha" -> 1L; "beta" -> 2L; "" -> 3L; else -> return null }
        val p = core.split('.')
        if (p.size !in 2..3) return null
        val n = p.map { it.toIntOrNull() ?: return null }
        val major = n[0]; val minor = n[1]; val patch = n.getOrElse(2) { 0 }
        if (major !in 0..99 || minor !in 0..999 || patch !in 0..99) return null
        return stage * 100_000_000L + major * 100_000L + minor * 100L + patch
    }
}

object Updater {
    private const val API = "https://api.github.com/repos/LiqidIam/walker/releases/latest"
    private const val ASSET = "walker.apk"
    val available = MutableStateFlow<UpdateInfo?>(null)
    val progress = MutableStateFlow<Float?>(null)

    fun currentCode(ctx: Context): Long =
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0))

    fun currentName(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    /** Возвращает текст для пользователя (или null, если сообщать нечего / найдено обновление). */
    suspend fun check(ctx: Context, manual: Boolean): String? {
        val prefs = ctx.getSharedPreferences("upd", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!manual && now - prefs.getLong("last", 0L) < 6 * 3600_000L) return null
        return try {
            val j = withContext(Dispatchers.IO) { JSONObject(httpGet(API)) }
            prefs.edit().putLong("last", now).apply()
            val tag = j.getString("tag_name")
            val code = Version.code(tag) ?: return "Не удалось разобрать версию $tag"
            var url: String? = null
            val assets = j.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name") == ASSET) url = a.getString("browser_download_url")
            }
            if (code > currentCode(ctx) && url != null) {
                available.value = UpdateInfo(tag, j.optString("body"), url)
                null
            } else "У вас последняя версия"
        } catch (e: Exception) {
            if (manual) "Не удалось проверить обновления" else null
        }
    }

    suspend fun updateNow(act: Activity, info: UpdateInfo) {
        fun say(s: String) = act.runOnUiThread { Toast.makeText(act, s, Toast.LENGTH_LONG).show() }
        if (!act.packageManager.canRequestPackageInstalls()) {
            say("Разреши установку из Walker и нажми «Обновить» ещё раз")
            act.runOnUiThread {
                act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
            }
            return
        }
        val file = try { download(act, info.url) } catch (e: Exception) { null }
        progress.value = null
        if (file == null) { say("Не удалось скачать обновление"); return }
        val uri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", file)
        act.runOnUiThread {
            act.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }
    }

    private fun httpGet(u: String): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 15000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "walker-app")
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    private suspend fun download(ctx: Context, url: String): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val f = File(dir, "walker.apk")
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000
        try {
            val total = c.contentLengthLong
            progress.value = 0f
            c.inputStream.use { i ->
                f.outputStream().use { o ->
                    val buf = ByteArray(65536)
                    var done = 0L
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        if (total > 0) progress.value = done.toFloat() / total
                    }
                }
            }
        } finally { c.disconnect() }
        f
    }
}
