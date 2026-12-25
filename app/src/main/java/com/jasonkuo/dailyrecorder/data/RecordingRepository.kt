package com.jasonkuo.dailyrecorder.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.core.content.ContextCompat
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.audio.AacCodec
import com.jasonkuo.dailyrecorder.audio.M4aRecorder
import com.jasonkuo.dailyrecorder.audio.WavFile
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

data class Recording(
    val file: File,
    val day: LocalDate,
    val durationMs: Long,
    val sizeBytes: Long,
    val modifiedAt: Long,
    val sampleRate: Int,
    val channels: Int,
) {
    val name: String get() = file.nameWithoutExtension
    val path: String get() = file.absolutePath
    val extension: String get() = file.extension.lowercase()
    val isM4a: Boolean get() = extension == "m4a"
    val formatLabel: String get() = if (isM4a) "M4A" else "WAV"
}

data class DayGroup(val day: LocalDate, val recordings: List<Recording>) {
    val totalDurationMs: Long get() = recordings.sumOf { it.durationMs }
}

data class LibrarySnapshot(
    val days: List<DayGroup>,
    val rootRecordings: List<Recording>,
)

/**
 * 录音按天存放：
 * - 已授予公共存储权限时：/storage/emulated/0/Recordings/每日录音/yyyy-MM-dd/xxx.m4a（或 .wav）
 * - 未授予权限时降级保存到 App 私有目录，避免录音失败。
 */
class RecordingRepository(context: Context) {
    private val appContext = context.applicationContext

    private val privateRoot: File = File(
        appContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: appContext.filesDir,
        "recordings"
    )

    private val publicRoot: File = File(
        Environment.getExternalStorageDirectory(),
        "Recordings/每日录音"
    )

    fun hasPublicStorageAccess(): Boolean = Companion.hasPublicStorageAccess(appContext)

    fun currentRoot(): File = (if (hasPublicStorageAccess()) publicRoot else privateRoot).apply { mkdirs() }

    /** 检查目标存储目录是否有足够剩余空间（默认 50 MB）。 */
    fun hasEnoughStorage(minBytes: Long = 50L * 1024 * 1024): Boolean = runCatching {
        val dir = currentRoot()
        StatFs(dir.absolutePath).availableBytes >= minBytes
    }.getOrDefault(true)

    fun dayDir(day: LocalDate): File = File(currentRoot(), day.toString()).apply { mkdirs() }

    fun newRecordingFile(ext: String = "wav"): File {
        val today = LocalDate.now()
        val date = today.format(DateTimeFormatter.ofPattern("yyyyMMdd"))
        val time = LocalTime.now().format(DateTimeFormatter.ofPattern("HHmmss"))
        val prefix = LocaleHelper.wrapContext(appContext).getString(R.string.default_recording_prefix)
        return uniqueFile(dayDir(today), "${prefix}${date}_${time}", ext)
    }

    fun uniqueFile(dir: File, baseName: String, ext: String = "wav"): File {
        val base = sanitize(baseName).ifBlank { "audio" }
        val cleanExt = ext.trimStart('.').ifBlank { "wav" }
        var f = File(dir, "$base.$cleanExt")
        var i = 1
        while (f.exists()) {
            f = File(dir, "${base}_$i.$cleanExt")
            i++
        }
        return f
    }

    fun notifyMediaScanner(vararg files: File) {
        val paths = files.map { it.absolutePath }.toTypedArray()
        if (paths.isEmpty()) return
        try {
            MediaScannerConnection.scanFile(appContext, paths, null, null)
        } catch (_: Exception) {
        }
    }

    /**
     * 授予公共存储权限后，把旧版本保存在私有目录的录音自动迁移到 Recordings/每日录音/，
     * 避免旧录音消失。
     */
    fun migratePrivateToPublic(onMoved: (oldPath: String, newPath: String) -> Unit = { _, _ -> }) {
        if (!hasPublicStorageAccess()) return
        val dirs = privateRoot.listFiles { f -> f.isDirectory } ?: return
        for (dir in dirs) {
            val day = runCatching { LocalDate.parse(dir.name) }.getOrNull() ?: continue
            val files = dir.listFiles { f ->
                f.isFile && (f.extension.equals("wav", ignoreCase = true) || f.extension.equals("m4a", ignoreCase = true))
            }.orEmpty()
            if (files.isEmpty()) continue
            val targetDir = File(publicRoot, day.toString()).apply { mkdirs() }
            for (src in files) {
                val dst = uniqueFile(targetDir, src.nameWithoutExtension, src.extension)
                val modified = src.lastModified()
                val moved = src.renameTo(dst) || runCatching {
                    src.copyTo(dst, overwrite = true)
                    src.delete()
                }.getOrDefault(false)
                if (moved) {
                    dst.setLastModified(modified)
                    onMoved(src.absolutePath, dst.absolutePath)
                    notifyMediaScanner(dst)
                }
            }
            if (dir.listFiles().isNullOrEmpty()) dir.delete()
        }
    }

    /**
     * 恢复因进程意外被杀残留的 ADTS 暂存录音（*.aac.rec），无损封装为标准 M4A。
     */
    fun recoverInterruptedRecordings(activeRecordingFile: File?): Int {
        val root = currentRoot()
        val dirs = root.listFiles { f -> f.isDirectory } ?: return 0
        val activeStagingPath = activeRecordingFile?.let {
            File(it.parentFile, "${it.nameWithoutExtension}${M4aRecorder.STAGING_SUFFIX}").absolutePath
        }
        var recovered = 0
        for (dir in dirs) {
            if (runCatching { LocalDate.parse(dir.name) }.getOrNull() == null) continue
            val stagings = dir.listFiles { f ->
                f.isFile && f.name.endsWith(M4aRecorder.STAGING_SUFFIX, ignoreCase = true)
            }.orEmpty()
            for (staging in stagings) {
                if (staging.absolutePath == activeStagingPath) continue
                if (staging.length() <= 64L) {
                    staging.delete()
                    continue
                }
                val baseName = staging.name.removeSuffix(M4aRecorder.STAGING_SUFFIX)
                val target = uniqueFile(dir, baseName, "m4a")
                val modified = staging.lastModified()
                val ok = runCatching { AacCodec.adtsToM4a(staging, target) }.isSuccess
                if (ok) {
                    target.setLastModified(modified)
                    staging.delete()
                    notifyMediaScanner(target)
                    recovered++
                }
            }
        }
        return recovered
    }

    fun loadAll(exclude: File?): List<DayGroup> = loadLibrary(exclude).days

    /** 同时扫描按天子目录与根目录（Recordings/每日录音/）直接存放的音频文件。 */
    fun loadLibrary(exclude: File?): LibrarySnapshot {
        val root = currentRoot()
        val children = root.listFiles() ?: return LibrarySnapshot(emptyList(), emptyList())
        val seenPaths = HashSet<String>()
        val zone = ZoneId.systemDefault()

        val rootRecs = children
            .filter { f ->
                f.isFile &&
                    (f.extension.equals("wav", ignoreCase = true) || f.extension.equals("m4a", ignoreCase = true)) &&
                    f.absolutePath != exclude?.absolutePath
            }
            .map { f ->
                seenPaths += f.absolutePath
                val day = Instant.ofEpochMilli(f.lastModified()).atZone(zone).toLocalDate()
                readRecording(f, day)
            }
            .sortedByDescending { it.modifiedAt }

        val groups = children
            .filter { it.isDirectory }
            .mapNotNull { dir ->
                val day = runCatching { LocalDate.parse(dir.name) }.getOrNull() ?: return@mapNotNull null
                val recs = dir.listFiles { f ->
                    f.isFile && (f.extension.equals("wav", ignoreCase = true) || f.extension.equals("m4a", ignoreCase = true))
                }
                    .orEmpty()
                    .filter { it.absolutePath != exclude?.absolutePath }
                    .map { f ->
                        seenPaths += f.absolutePath
                        readRecording(f, day)
                    }
                    .sortedWith(compareByDescending<Recording> { it.modifiedAt }.thenByDescending { it.name })
                if (recs.isEmpty()) null else DayGroup(day, recs)
            }
            .sortedByDescending { it.day }

        // 清理已不存在文件的缓存，避免内存缓慢增长
        if (metaCache.size > seenPaths.size + 32) {
            metaCache.keys.retainAll(seenPaths)
        }
        return LibrarySnapshot(days = groups, rootRecordings = rootRecs)
    }

    private fun readRecording(f: File, day: LocalDate): Recording {
        val path = f.absolutePath
        val size = f.length()
        val modified = f.lastModified()
        val cached = metaCache[path]
        if (cached != null && cached.sizeBytes == size && cached.modifiedAt == modified) {
            return Recording(
                file = f,
                day = day,
                durationMs = cached.durationMs,
                sizeBytes = size,
                modifiedAt = modified,
                sampleRate = cached.sampleRate,
                channels = cached.channels,
            )
        }
        val (durationMs, sampleRate, channels) = if (f.extension.equals("wav", ignoreCase = true)) {
            WavFile.repairIfNeeded(f)
            val info = WavFile.readInfo(f)
            Triple(info?.durationMs ?: 0L, info?.sampleRate ?: 0, info?.channels ?: 0)
        } else {
            readM4aMetadata(f)
        }
        val finalSize = f.length()
        val finalModified = f.lastModified()
        if (durationMs > 0L) {
            metaCache[path] = CachedMeta(finalSize, finalModified, durationMs, sampleRate, channels)
        }
        return Recording(
            file = f,
            day = day,
            durationMs = durationMs,
            sizeBytes = finalSize,
            modifiedAt = finalModified,
            sampleRate = sampleRate,
            channels = channels,
        )
    }

    private fun readM4aMetadata(file: File): Triple<Long, Int, Int> {
        var durationMs = 0L
        var rate = 0
        var ch = 0
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            if (trackIndex != null) {
                val fmt = extractor.getTrackFormat(trackIndex)
                durationMs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) / 1000L else 0L
                rate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
                ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
            }
        } catch (_: Exception) {
        } finally {
            extractor.release()
        }
        if (durationMs <= 0L) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                if (rate <= 0) {
                    rate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() ?: 0
                }
            } catch (_: Exception) {
            } finally {
                runCatching { retriever.release() }
            }
        }
        return Triple(durationMs, rate, ch)
    }

    fun delete(rec: Recording): Boolean {
        val ok = rec.file.delete()
        if (ok) {
            metaCache.remove(rec.path)
            notifyMediaScanner(rec.file)
            val root = currentRoot()
            rec.file.parentFile?.let { dir ->
                if (dir != root && dir.listFiles().isNullOrEmpty()) dir.delete()
            }
        }
        return ok
    }

    fun rename(rec: Recording, newName: String): File? {
        val clean = sanitize(newName)
        if (clean.isBlank()) return null
        val target = File(rec.file.parentFile, "$clean.${rec.extension}")
        if (target.exists()) return null
        val modified = rec.file.lastModified()
        val ok = rec.file.renameTo(target)
        if (ok) {
            target.setLastModified(modified)
            metaCache.remove(rec.path)?.let { metaCache[target.absolutePath] = it }
            notifyMediaScanner(rec.file, target)
            return target
        }
        return null
    }

    private fun sanitize(name: String) = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")

    private data class CachedMeta(
        val sizeBytes: Long,
        val modifiedAt: Long,
        val durationMs: Long,
        val sampleRate: Int,
        val channels: Int,
    )

    companion object {
        private val metaCache = ConcurrentHashMap<String, CachedMeta>()

        fun hasPublicStorageAccess(context: Context): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Environment.isExternalStorageManager()
            } else {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ) == PackageManager.PERMISSION_GRANTED
            }
    }
}
