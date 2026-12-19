package com.jasonkuo.dailyrecorder.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jasonkuo.dailyrecorder.audio.AacCodec
import com.jasonkuo.dailyrecorder.audio.AudioChapter
import com.jasonkuo.dailyrecorder.audio.AudioPlayer
import com.jasonkuo.dailyrecorder.audio.BluetoothMicManager
import com.jasonkuo.dailyrecorder.audio.BtMicState
import com.jasonkuo.dailyrecorder.audio.Mp4Chapters
import com.jasonkuo.dailyrecorder.audio.WavFile
import com.jasonkuo.dailyrecorder.data.AppSettings
import com.jasonkuo.dailyrecorder.data.AudioQuality
import com.jasonkuo.dailyrecorder.data.DayGroup
import com.jasonkuo.dailyrecorder.data.MicSource
import com.jasonkuo.dailyrecorder.data.Recording
import com.jasonkuo.dailyrecorder.data.RecordingRepository
import com.jasonkuo.dailyrecorder.data.SaveFormat
import com.jasonkuo.dailyrecorder.service.RecordingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = RecordingRepository(app)
    private val bt = BluetoothMicManager(app)
    private val settings = AppSettings(app)

    val btState: StateFlow<BtMicState> = bt.state
    val recorderState: StateFlow<RecordingService.RecorderState> = RecordingService.state
    val saveFormat: StateFlow<SaveFormat> = settings.saveFormat
    val micSource: StateFlow<MicSource> = settings.micSource
    val audioQuality: StateFlow<AudioQuality> = settings.audioQuality
    val fixedIntroPath: StateFlow<String?> = settings.fixedIntroPath
    val fixedOutroPath: StateFlow<String?> = settings.fixedOutroPath
    val useFixedIntro: StateFlow<Boolean> = settings.useFixedIntro
    val useFixedOutro: StateFlow<Boolean> = settings.useFixedOutro
    val lastChapter: StateFlow<String> = settings.lastChapter
    val lastMergedPath: StateFlow<String?> = settings.lastMergedPath

    private val _days = MutableStateFlow<List<DayGroup>>(emptyList())
    val days: StateFlow<List<DayGroup>> = _days.asStateFlow()

    private val _hasPublicStorage = MutableStateFlow(repo.hasPublicStorageAccess())
    val hasPublicStorage: StateFlow<Boolean> = _hasPublicStorage.asStateFlow()

    /** 非空时显示全屏进度对话框。 */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /** 从批量管理页点击“合并”时暂存的预选文件路径。 */
    private var pendingConcatPaths: List<String> = emptyList()

    val player = AudioPlayer(app, viewModelScope) { toast(it) }

    init {
        bt.startMonitoring()
        viewModelScope.launch {
            recorderState.map { it.status to it.file }.distinctUntilChanged().collect { refresh() }
        }
        viewModelScope.launch {
            recorderState.map { it.error }.filterNotNull().collect {
                toast(it)
                RecordingService.consumeError()
            }
        }
        viewModelScope.launch {
            recorderState.map { it.lastSaved }.filterNotNull().collect {
                toast("录音已保存：${it.name}")
                RecordingService.consumeLastSaved()
            }
        }
    }

    fun toast(msg: String) {
        _messages.tryEmit(msg)
    }

    fun setSaveFormat(format: SaveFormat) {
        settings.setSaveFormat(format)
    }

    fun setMicSource(source: MicSource) {
        settings.setMicSource(source)
    }

    fun setAudioQuality(quality: AudioQuality) {
        settings.setAudioQuality(quality)
    }

    fun setFixedIntro(path: String?) = settings.setFixedIntro(path)
    fun setFixedOutro(path: String?) = settings.setFixedOutro(path)
    fun setUseFixedIntro(enabled: Boolean) = settings.setUseFixedIntro(enabled)
    fun setUseFixedOutro(enabled: Boolean) = settings.setUseFixedOutro(enabled)
    fun setLastChapter(chapter: String) = settings.setLastChapter(chapter)

    fun refreshBt() = bt.refresh()

    fun refreshStorageAndList() {
        val granted = repo.hasPublicStorageAccess()
        _hasPublicStorage.value = granted
        viewModelScope.launch {
            if (granted) {
                withContext(Dispatchers.IO) {
                    repo.migratePrivateToPublic { oldPath, newPath ->
                        settings.replacePath(oldPath, newPath)
                    }
                }
            }
            refresh()
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val exclude = recorderState.value.file
            _days.value = withContext(Dispatchers.IO) { repo.loadAll(exclude) }
        }
    }

    // ---------------- 录音控制 ----------------

    fun startRecording(useBluetooth: Boolean) {
        if (recorderState.value.isActive) return
        player.stop()
        RecordingService.start(getApplication(), useBluetooth)
    }

    fun stopRecording() = RecordingService.stop(getApplication())
    fun pauseRecording() = RecordingService.pause(getApplication())
    fun resumeRecording() = RecordingService.resume(getApplication())

    // ---------------- 文件管理 ----------------

    fun setPendingConcatPaths(paths: List<String>) {
        pendingConcatPaths = paths
    }

    fun consumePendingConcatPaths(): List<String> {
        val list = pendingConcatPaths
        pendingConcatPaths = emptyList()
        return list
    }

    fun delete(rec: Recording) {
        player.stopIf(rec.file)
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { repo.delete(rec) }
            if (ok) settings.replacePath(rec.path, null)
            toast(if (ok) "已删除" else "删除失败")
            refresh()
        }
    }

    fun deleteBatch(recs: List<Recording>, onDone: () -> Unit = {}) {
        if (recs.isEmpty()) return
        recs.forEach { player.stopIf(it.file) }
        viewModelScope.launch {
            _busy.value = "正在删除 ${recs.size} 条录音…"
            val count = withContext(Dispatchers.IO) {
                var okCount = 0
                recs.forEach { rec ->
                    if (repo.delete(rec)) {
                        settings.replacePath(rec.path, null)
                        okCount++
                    }
                }
                okCount
            }
            _busy.value = null
            toast("已删除 $count 条录音")
            refresh()
            onDone()
        }
    }

    fun deleteDays(groups: List<DayGroup>, onDone: () -> Unit = {}) {
        val recs = groups.flatMap { it.recordings }
        if (recs.isEmpty()) return
        recs.forEach { player.stopIf(it.file) }
        viewModelScope.launch {
            _busy.value = "正在删除 ${groups.size} 天的录音…"
            val count = withContext(Dispatchers.IO) {
                var okCount = 0
                recs.forEach { rec ->
                    if (repo.delete(rec)) {
                        settings.replacePath(rec.path, null)
                        okCount++
                    }
                }
                okCount
            }
            _busy.value = null
            toast("已删除 ${groups.size} 天（共 $count 条录音）")
            refresh()
            onDone()
        }
    }

    fun convertBatchToM4a(recs: List<Recording>, onDone: () -> Unit = {}) {
        val wavs = recs.filter { !it.isM4a }
        if (wavs.isEmpty()) {
            toast("所选录音均已是 M4A 格式")
            return
        }
        viewModelScope.launch {
            _busy.value = "正在批量转换为 M4A…"
            val (okCount, failCount) = withContext(Dispatchers.IO) {
                var ok = 0
                var fail = 0
                wavs.forEachIndexed { idx, rec ->
                    _busy.value = "正在转换 ${idx + 1}/${wavs.size}…"
                    val res = runCatching {
                        val dst = repo.uniqueFile(rec.file.parentFile!!, rec.name, "m4a")
                        AacCodec.wavToM4a(rec.file, dst, bitrate = targetBitrateFor(rec.file))
                        dst
                    }
                    if (res.isSuccess) {
                        res.getOrNull()?.let { repo.notifyMediaScanner(it) }
                        ok++
                    } else fail++
                }
                ok to fail
            }
            _busy.value = null
            toast(if (failCount == 0) "已将 $okCount 条录音另存为 M4A" else "转换完成：成功 $okCount 条，失败 $failCount 条")
            refresh()
            onDone()
        }
    }

    fun shareBatch(context: Context, recs: List<Recording>) {
        if (recs.isEmpty()) return
        if (recs.size == 1) {
            share(context, recs.first())
            return
        }
        val uris = ArrayList(
            recs.map { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it.file) }
        )
        val mime = when {
            recs.all { it.isM4a } -> "audio/mp4"
            recs.all { !it.isM4a } -> "audio/wav"
            else -> "audio/*"
        }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = mime
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享 ${recs.size} 条录音"))
    }

    fun rename(rec: Recording, newName: String) {
        player.stopIf(rec.file)
        viewModelScope.launch {
            val newFile = withContext(Dispatchers.IO) { repo.rename(rec, newName) }
            if (newFile != null) settings.replacePath(rec.path, newFile.absolutePath)
            toast(if (newFile != null) "已重命名" else "重命名失败（名称为空或已存在）")
            refresh()
        }
    }

    private fun targetBitrateFor(wav: File): Int? {
        val info = WavFile.readInfo(wav) ?: return null
        return audioQuality.value.bitrateFor(info.sampleRate, info.channels)
    }

    fun convertToM4a(rec: Recording) {
        if (rec.isM4a) return
        viewModelScope.launch {
            _busy.value = "正在转换为 M4A…"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val dst = repo.uniqueFile(rec.file.parentFile!!, rec.name, "m4a")
                    AacCodec.wavToM4a(rec.file, dst, bitrate = targetBitrateFor(rec.file)) { p ->
                        _busy.value = "正在转换为 M4A… ${(p * 100).toInt()}%"
                    }
                    dst
                }
            }
            _busy.value = null
            result
                .onSuccess {
                    repo.notifyMediaScanner(it)
                    toast("已另存为 M4A：${it.name}")
                    refresh()
                }
                .onFailure { toast("转换失败：${it.message}") }
        }
    }

    fun share(context: Context, rec: Recording) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", rec.file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (rec.isM4a) "audio/mp4" else "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享录音"))
    }

    // ---------------- 剪裁 ----------------

    fun trim(src: File, startMs: Long, endMs: Long, overwrite: Boolean, onDone: () -> Unit) {
        if (endMs - startMs < 100) {
            toast("选区太短")
            return
        }
        player.stop()
        val srcIsM4a = src.extension.equals("m4a", ignoreCase = true)
        val targetFormat = if (overwrite) {
            if (srcIsM4a) SaveFormat.M4A else SaveFormat.WAV
        } else {
            saveFormat.value
        }
        viewModelScope.launch {
            _busy.value = "正在剪裁…"
            val result = withContext(Dispatchers.IO) {
                val temps = mutableListOf<File>()
                runCatching {
                    val cacheDir = getApplication<Application>().cacheDir
                    val wavSrc = if (srcIsM4a) {
                        _busy.value = "正在解码音频…"
                        File.createTempFile("trim_dec_", ".wav", cacheDir).also {
                            temps += it
                            AacCodec.decodeToWav(src, it)
                        }
                    } else src

                    _busy.value = "正在剪裁…"
                    when {
                        overwrite && targetFormat == SaveFormat.WAV -> {
                            val tmp = File(src.parentFile, src.name + ".tmp").also { temps += it }
                            WavFile.trim(wavSrc, tmp, startMs, endMs)
                            if (!tmp.renameTo(src)) throw IOException("覆盖原文件失败")
                            src
                        }
                        overwrite && targetFormat == SaveFormat.M4A -> {
                            val trimmedWav = File.createTempFile("trim_out_", ".wav", cacheDir).also { temps += it }
                            WavFile.trim(wavSrc, trimmedWav, startMs, endMs)
                            _busy.value = "正在编码为 M4A…"
                            val tmpM4a = File(src.parentFile, src.name + ".tmp").also { temps += it }
                            AacCodec.wavToM4a(trimmedWav, tmpM4a, bitrate = targetBitrateFor(trimmedWav)) { p ->
                                _busy.value = "正在编码为 M4A… ${(p * 100).toInt()}%"
                            }
                            if (!tmpM4a.renameTo(src)) throw IOException("覆盖原文件失败")
                            src
                        }
                        targetFormat == SaveFormat.WAV -> {
                            val dst = repo.uniqueFile(src.parentFile!!, src.nameWithoutExtension + "_剪裁", "wav")
                            WavFile.trim(wavSrc, dst, startMs, endMs)
                            dst
                        }
                        else -> {
                            val trimmedWav = File.createTempFile("trim_out_", ".wav", cacheDir).also { temps += it }
                            WavFile.trim(wavSrc, trimmedWav, startMs, endMs)
                            _busy.value = "正在编码为 M4A…"
                            val dst = repo.uniqueFile(src.parentFile!!, src.nameWithoutExtension + "_剪裁", "m4a")
                            AacCodec.wavToM4a(trimmedWav, dst, bitrate = targetBitrateFor(trimmedWav)) { p ->
                                _busy.value = "正在编码为 M4A… ${(p * 100).toInt()}%"
                            }
                            dst
                        }
                    }
                }.also {
                    temps.forEach { it.delete() }
                }
            }
            _busy.value = null
            result
                .onSuccess {
                    repo.notifyMediaScanner(it)
                    toast("已保存：${it.name}")
                    refresh()
                    onDone()
                }
                .onFailure { toast("剪裁失败：${it.message}") }
        }
    }

    // ---------------- 拼接 ----------------

    fun concat(files: List<File>, outputName: String, onDone: () -> Unit) {
        if (files.size < 2) {
            toast("请至少选择 2 段录音")
            return
        }
        player.stop()
        val targetFormat = saveFormat.value
        viewModelScope.launch {
            _busy.value = "正在准备拼接…"
            val result = withContext(Dispatchers.IO) {
                val temps = mutableListOf<File>()
                runCatching {
                    val cacheDir = getApplication<Application>().cacheDir
                    val wavSources = files.mapIndexed { idx, f ->
                        if (f.extension.equals("wav", ignoreCase = true)) {
                            f
                        } else {
                            _busy.value = "正在解码第 ${idx + 1}/${files.size} 段…"
                            File.createTempFile("concat_dec_${idx}_", ".wav", cacheDir).also {
                                temps += it
                                AacCodec.decodeToWav(f, it)
                            }
                        }
                    }
                    // 按各段实际时长与原文件名生成章节列表
                    var cursorMs = 0L
                    val chapters = files.mapIndexed { idx, orig ->
                        val durMs = (WavFile.readInfo(wavSources[idx])?.durationMs ?: 0L).coerceAtLeast(1L)
                        AudioChapter(
                            title = orig.nameWithoutExtension,
                            startMs = cursorMs,
                            durationMs = durMs,
                        ).also { cursorMs += durMs }
                    }
                    val name = outputName.ifBlank {
                        "合并_" + LocalTime.now().format(DateTimeFormatter.ofPattern("HHmmss"))
                    }
                    if (targetFormat == SaveFormat.WAV) {
                        val dst = repo.uniqueFile(repo.dayDir(LocalDate.now()), name, "wav")
                        WavFile.concat(wavSources, dst) { p -> _busy.value = "正在拼接… ${(p * 100).toInt()}%" }
                        dst
                    } else {
                        val mergedWav = File.createTempFile("concat_out_", ".wav", cacheDir).also { temps += it }
                        WavFile.concat(wavSources, mergedWav) { p -> _busy.value = "正在拼接… ${(p * 100).toInt()}%" }
                        _busy.value = "正在编码为 M4A…"
                        val dst = repo.uniqueFile(repo.dayDir(LocalDate.now()), name, "m4a")
                        AacCodec.wavToM4a(mergedWav, dst, bitrate = targetBitrateFor(mergedWav)) { p ->
                            _busy.value = "正在编码为 M4A… ${(p * 100).toInt()}%"
                        }
                        _busy.value = "正在写入章节信息…"
                        Mp4Chapters.writeChapters(dst, chapters)
                        dst
                    }
                }.also {
                    temps.forEach { it.delete() }
                }
            }
            _busy.value = null
            result
                .onSuccess {
                    repo.notifyMediaScanner(it)
                    settings.setLastMergedPath(it.absolutePath)
                    toast("合并完成，已保存到今天：${it.name}")
                    refresh()
                    onDone()
                }
                .onFailure { toast("拼接失败：${it.message}") }
        }
    }

    override fun onCleared() {
        bt.stopMonitoring()
        player.stop()
        super.onCleared()
    }
}
