package com.jasonkuo.dailyrecorder.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val notes: String,
    val htmlUrl: String,
    val apkUrl: String?,
    val apkSize: Long,
)

/**
 * 通过 GitHub Releases 公开 API 检查最新正式版本并下载安装 APK。
 * 需在 IO 线程调用网络方法。
 */
object UpdateChecker {
    private const val LATEST_API = "https://api.github.com/repos/JasonKuoBJ/VoiceBind/releases/latest"

    fun currentVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
    }.getOrDefault("1.0.0")

    fun fetchLatest(): ReleaseInfo {
        val conn = (URL(LATEST_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "VoiceBind-Android")
        }
        try {
            val code = conn.responseCode
            if (code != 200) throw IOException("HTTP $code")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            val cleanVer = tag.removePrefix("v").removePrefix("V")
            val notes = json.optString("body", "").trim()
            val htmlUrl = json.optString("html_url", "https://github.com/JasonKuoBJ/VoiceBind/releases")

            var apkUrl: String? = null
            var apkSize = 0L
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = a.optString("browser_download_url", "").takeIf { it.isNotBlank() }
                        apkSize = a.optLong("size", 0L)
                        break
                    }
                }
            }
            return ReleaseInfo(tag, cleanVer, notes, htmlUrl, apkUrl, apkSize)
        } finally {
            conn.disconnect()
        }
    }

    /** 语义化版本比较：remote > local 返回 true。 */
    fun isNewer(remote: String, local: String): Boolean {
        val r = remote.removePrefix("v").removePrefix("V").split(".").map { it.toIntOrNull() ?: 0 }
        val l = local.removePrefix("v").removePrefix("V").split(".").map { it.toIntOrNull() ?: 0 }
        val max = maxOf(r.size, l.size)
        for (i in 0 until max) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    fun downloadApk(context: Context, apkUrl: String, onProgress: (Float) -> Unit): File {
        val dst = File(context.cacheDir, "voicebind_update.apk")
        val tmp = File(context.cacheDir, "voicebind_update.apk.part")
        var url = apkUrl
        var redirects = 0
        var conn: HttpURLConnection
        while (true) {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "VoiceBind-Android")
            }
            val code = conn.responseCode
            if (code in 301..308 && redirects < 6) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("Invalid redirect")
                url = loc
                redirects++
            } else if (code == 200) {
                break
            } else {
                conn.disconnect()
                throw IOException("HTTP $code")
            }
        }
        try {
            val total = conn.contentLengthLong
            var downloaded = 0L
            conn.inputStream.use { input ->
                BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        if (total > 0) onProgress((downloaded.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) throw IOException("Failed to save APK")
            onProgress(1f)
            return dst
        } catch (e: Exception) {
            tmp.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    fun installApk(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
