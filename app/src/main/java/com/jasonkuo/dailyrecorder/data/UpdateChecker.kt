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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val notes: String,
    val htmlUrl: String,
    val apkUrl: String?,
    val apkSize: Long,
)

data class DownloadProgress(
    val routeIndex: Int,
    val routeCount: Int,
    val isMirror: Boolean,
    val downloadedBytes: Long,
    val totalBytes: Long,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else -1f
}

/** 可随时中断下载的句柄（会立即断开底层 HTTP 连接）。 */
class DownloadHandle {
    private val cancelled = AtomicBoolean(false)
    private val activeConn = AtomicReference<HttpURLConnection?>(null)

    val isCancelled: Boolean get() = cancelled.get()

    internal fun attach(conn: HttpURLConnection?) {
        activeConn.set(conn)
        if (cancelled.get() && conn != null) {
            runCatching { conn.disconnect() }
        }
    }

    fun cancel() {
        cancelled.set(true)
        activeConn.getAndSet(null)?.let { conn ->
            runCatching { conn.disconnect() }
        }
    }
}

/**
 * 通过 GitHub Releases 公开 API 检查最新正式版本并下载安装 APK。
 * 需在 IO 线程调用网络方法。
 */
object UpdateChecker {
    private const val LATEST_API = "https://api.github.com/repos/JasonKuoBJ/Voxfolio/releases/latest"
    private const val LATEST_WEB = "https://github.com/JasonKuoBJ/Voxfolio/releases/latest"
    private const val REPO_BASE = "https://github.com/JasonKuoBJ/Voxfolio"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val MIN_VALID_APK_BYTES = 100 * 1024L

    /** 国内直连 GitHub Releases 经常卡住，按顺序自动尝试直连 + 常用镜像线路。 */
    private val MIRROR_PREFIXES = listOf(
        "https://ghfast.top/",
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
    )

    internal fun buildCandidateUrls(apkUrl: String): List<Pair<String, Boolean>> = buildList {
        add(apkUrl to false)
        if (apkUrl.startsWith("https://github.com/", ignoreCase = true)) {
            MIRROR_PREFIXES.forEach { prefix -> add("$prefix$apkUrl" to true) }
        }
    }

    fun currentVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0.0"
    }.getOrDefault("1.0.0")

    fun fetchLatest(): ReleaseInfo {
        var lastError: Exception? = null
        try {
            return fetchLatestFromApi()
        } catch (e: Exception) {
            lastError = e
        }
        // 国内直连 api.github.com 失败时，自动通过镜像解析最新 Release 标签
        for (prefix in MIRROR_PREFIXES) {
            try {
                return fetchLatestFromMirror(prefix)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IOException("Unable to reach GitHub")
    }

    private fun fetchLatestFromApi(): ReleaseInfo {
        val conn = (URL(LATEST_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = 10_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Voxfolio-Android")
        }
        try {
            val code = conn.responseCode
            if (code != 200) throw IOException("HTTP $code")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            val cleanVer = tag.removePrefix("v").removePrefix("V")
            val notes = json.optString("body", "").trim()
            val htmlUrl = json.optString("html_url", "$REPO_BASE/releases")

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

    private fun fetchLatestFromMirror(mirrorPrefix: String): ReleaseInfo {
        val conn = (URL("$mirrorPrefix$LATEST_WEB").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = 10_000
            setRequestProperty("User-Agent", "Voxfolio-Android")
        }
        try {
            val code = conn.responseCode
            val finalUrl = conn.url?.toString().orEmpty()
            var tag = parseTagFromText(finalUrl)
            if (tag == null && code == 200) {
                val snippet = conn.inputStream.bufferedReader().use { reader ->
                    val buf = CharArray(32 * 1024)
                    val n = reader.read(buf)
                    if (n > 0) String(buf, 0, n) else ""
                }
                tag = parseTagFromText(snippet)
            }
            val resolvedTag = tag ?: throw IOException("Release tag not found (HTTP $code)")
            val cleanVer = resolvedTag.removePrefix("v").removePrefix("V")
            return ReleaseInfo(
                tagName = resolvedTag,
                versionName = cleanVer,
                notes = "",
                htmlUrl = "$REPO_BASE/releases/tag/$resolvedTag",
                apkUrl = "$REPO_BASE/releases/download/$resolvedTag/Voxfolio-$resolvedTag.apk",
                apkSize = 0L,
            )
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseTagFromText(text: String): String? {
        val match = Regex("""/releases/tag/(v?\d+(?:\.\d+)+)""").find(text)
        return match?.groupValues?.getOrNull(1)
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

    /**
     * 多线路自动回退下载 APK：优先直连，超时或失败后自动切换加速线路；
     * 下载完成后校验 ZIP/APK 文件头与文件大小，防止镜像返回错误页。
     */
    fun downloadApk(
        context: Context,
        apkUrl: String,
        expectedSize: Long = 0L,
        handle: DownloadHandle = DownloadHandle(),
        onProgress: (DownloadProgress) -> Unit,
    ): File {
        val candidates = buildCandidateUrls(apkUrl)
        var lastError: Exception? = null
        candidates.forEachIndexed { idx, (candidateUrl, isMirror) ->
            if (handle.isCancelled) throw IOException("Cancelled")
            onProgress(
                DownloadProgress(
                    routeIndex = idx + 1,
                    routeCount = candidates.size,
                    isMirror = isMirror,
                    downloadedBytes = 0L,
                    totalBytes = expectedSize,
                )
            )
            try {
                return downloadSingle(
                    context = context,
                    startUrl = candidateUrl,
                    expectedSize = expectedSize,
                    routeIndex = idx + 1,
                    routeCount = candidates.size,
                    isMirror = isMirror,
                    handle = handle,
                    onProgress = onProgress,
                )
            } catch (e: Exception) {
                if (handle.isCancelled) throw e
                lastError = e
            }
        }
        throw lastError ?: IOException("All download routes failed")
    }

    private fun downloadSingle(
        context: Context,
        startUrl: String,
        expectedSize: Long,
        routeIndex: Int,
        routeCount: Int,
        isMirror: Boolean,
        handle: DownloadHandle,
        onProgress: (DownloadProgress) -> Unit,
    ): File {
        val dst = File(context.cacheDir, "voxfolio_update.apk")
        val tmp = File(context.cacheDir, "voxfolio_update.apk.part")
        var url = startUrl
        var redirects = 0
        var conn: HttpURLConnection
        while (true) {
            if (handle.isCancelled) throw IOException("Cancelled")
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "Voxfolio-Android")
            }
            handle.attach(conn)
            val code = conn.responseCode
            if (code in 301..308 && redirects < 6) {
                val loc = conn.getHeaderField("Location")
                handle.attach(null)
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("Invalid redirect")
                url = URL(URL(url), loc).toString()
                redirects++
            } else if (code == 200) {
                break
            } else {
                handle.attach(null)
                conn.disconnect()
                throw IOException("HTTP $code")
            }
        }
        try {
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: expectedSize
            var downloaded = 0L
            var lastEmit = 0L
            conn.inputStream.use { input ->
                BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { out ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        if (handle.isCancelled) throw IOException("Cancelled")
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L || (total > 0 && downloaded >= total)) {
                            lastEmit = now
                            onProgress(
                                DownloadProgress(
                                    routeIndex = routeIndex,
                                    routeCount = routeCount,
                                    isMirror = isMirror,
                                    downloadedBytes = downloaded,
                                    totalBytes = total,
                                )
                            )
                        }
                    }
                }
            }
            if (!isValidApkFile(tmp, expectedSize)) {
                throw IOException("Invalid APK file")
            }
            if (dst.exists()) dst.delete()
            if (!tmp.renameTo(dst)) throw IOException("Failed to save APK")
            return dst
        } catch (e: Exception) {
            tmp.delete()
            throw e
        } finally {
            handle.attach(null)
            conn.disconnect()
        }
    }

    /** 校验 APK 魔数（ZIP 头 PK\x03\x04）与基本大小，避免镜像返回 HTML 错误页。 */
    internal fun isValidApkFile(file: File, expectedSize: Long = 0L): Boolean {
        if (!file.exists()) return false
        val len = file.length()
        if (len < MIN_VALID_APK_BYTES) return false
        if (expectedSize > 0L && len != expectedSize) return false
        val header = ByteArray(4)
        val read = file.inputStream().use { it.read(header) }
        return read == 4 &&
            header[0] == 0x50.toByte() && // 'P'
            header[1] == 0x4B.toByte() && // 'K'
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()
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
