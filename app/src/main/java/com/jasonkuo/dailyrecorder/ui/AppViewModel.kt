package com.jasonkuo.dailyrecorder.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.audio.AacCodec
import com.jasonkuo.dailyrecorder.audio.AudioChapter
import com.jasonkuo.dailyrecorder.audio.AudioGain
import com.jasonkuo.dailyrecorder.audio.AudioPlayer
import com.jasonkuo.dailyrecorder.audio.BluetoothMicManager
import com.jasonkuo.dailyrecorder.audio.BtMicDevice
import com.jasonkuo.dailyrecorder.audio.BtMicState
import com.jasonkuo.dailyrecorder.audio.Mp4Chapters
import com.jasonkuo.dailyrecorder.audio.WavFile
import com.jasonkuo.dailyrecorder.data.AppLanguage
import com.jasonkuo.dailyrecorder.data.AppOrientation
import com.jasonkuo.dailyrecorder.data.AppSettings
import com.jasonkuo.dailyrecorder.data.AppThemeMode
import com.jasonkuo.dailyrecorder.data.AudioQuality
import com.jasonkuo.dailyrecorder.data.BtGainLevel
import com.jasonkuo.dailyrecorder.data.DayGroup
import com.jasonkuo.dailyrecorder.data.DownloadHandle
import com.jasonkuo.dailyrecorder.data.DownloadProgress
import com.jasonkuo.dailyrecorder.data.LanPeer
import com.jasonkuo.dailyrecorder.data.LanTransferManager
import com.jasonkuo.dailyrecorder.data.LocaleHelper
import com.jasonkuo.dailyrecorder.data.MicSource
import com.jasonkuo.dailyrecorder.data.PlaybackOutput
import com.jasonkuo.dailyrecorder.data.ReceiverState
import com.jasonkuo.dailyrecorder.data.Recording
import com.jasonkuo.dailyrecorder.data.RecordingRepository
import com.jasonkuo.dailyrecorder.data.ReleaseInfo
import com.jasonkuo.dailyrecorder.data.SaveFormat
import com.jasonkuo.dailyrecorder.data.SendProgress
import com.jasonkuo.dailyrecorder.data.UpdateChecker
import com.jasonkuo.dailyrecorder.service.RecordingService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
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
    private val bt = BluetoothMicManager.getInstance(app)
    private val settings = AppSettings(app)

    val btState: StateFlow<BtMicState> = bt.state
    val recorderState: StateFlow<RecordingService.RecorderState> = RecordingService.state
    val saveFormat: StateFlow<SaveFormat> = settings.saveFormat
    val micSource: StateFlow<MicSource> = settings.micSource
    val playbackOutput: StateFlow<PlaybackOutput> = settings.playbackOutput
    val audioQuality: StateFlow<AudioQuality> = settings.audioQuality
    val btGain: StateFlow<BtGainLevel> = settings.btGain
    val phoneGain: StateFlow<BtGainLevel> = settings.phoneGain
    val voiceEnhance: StateFlow<Boolean> = settings.voiceEnhance
    val appLanguage: StateFlow<AppLanguage> = settings.appLanguage
    val themeMode: StateFlow<AppThemeMode> = settings.themeMode
    val orientation: StateFlow<AppOrientation> = settings.orientation
    val fixedIntroPath: StateFlow<String?> = settings.fixedIntroPath
    val fixedOutroPath: StateFlow<String?> = settings.fixedOutroPath
    val useFixedIntro: StateFlow<Boolean> = settings.useFixedIntro
    val useFixedOutro: StateFlow<Boolean> = settings.useFixedOutro
    val lastChapter: StateFlow<String> = settings.lastChapter
    val lastMergeTitle: StateFlow<String> = settings.lastMergeTitle
    val recentMergeTitles: StateFlow<List<String>> = settings.recentMergeTitles
    val lastMergedPath: StateFlow<String?> = settings.lastMergedPath
    val interruptAlertSound: StateFlow<Boolean> = settings.interruptAlertSound
    val interruptAlertFlash: StateFlow<Boolean> = settings.interruptAlertFlash
    val lastLanTarget: StateFlow<String> = settings.lastLanTarget

    private val lanTransfer = LanTransferManager(app, repo) { refresh() }
    val lanPeers: StateFlow<List<LanPeer>> = lanTransfer.peers
    val lanDiscovering: StateFlow<Boolean> = lanTransfer.discovering
    val lanReceiverState: StateFlow<ReceiverState> = lanTransfer.receiverState

    private val _lanSendProgress = MutableStateFlow<SendProgress?>(null)
    val lanSendProgress: StateFlow<SendProgress?> = _lanSendProgress.asStateFlow()
    private var lanSendJob: Job? = null
    private var pendingLanSendPaths: List<String> = emptyList()

    private val _availableUpdate = MutableStateFlow<ReleaseInfo?>(null)
    val availableUpdate: StateFlow<ReleaseInfo?> = _availableUpdate.asStateFlow()

    private val _checkingUpdate = MutableStateFlow(false)
    val checkingUpdate: StateFlow<Boolean> = _checkingUpdate.asStateFlow()

    private val _updateCheckMessage = MutableStateFlow<String?>(null)
    val updateCheckMessage: StateFlow<String?> = _updateCheckMessage.asStateFlow()

    data class UpdateDownloadState(
        val release: ReleaseInfo,
        val progress: DownloadProgress,
    )

    private val _updateDownload = MutableStateFlow<UpdateDownloadState?>(null)
    val updateDownload: StateFlow<UpdateDownloadState?> = _updateDownload.asStateFlow()

    private var updateDownloadJob: Job? = null
    private var updateDownloadHandle: DownloadHandle? = null

    val currentVersion: String = UpdateChecker.currentVersion(app)

    private val _days = MutableStateFlow<List<DayGroup>>(emptyList())
    val days: StateFlow<List<DayGroup>> = _days.asStateFlow()

    private val _rootRecordings = MutableStateFlow<List<Recording>>(emptyList())
    val rootRecordings: StateFlow<List<Recording>> = _rootRecordings.asStateFlow()

    private val _hasPublicStorage = MutableStateFlow(repo.hasPublicStorageAccess())
    val hasPublicStorage: StateFlow<Boolean> = _hasPublicStorage.asStateFlow()

    /** 非空时显示全屏进度对话框。 */
    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /** 从批量管理页点击“合并”时暂存的预选文件路径。 */
    private var pendingConcatPaths: List<String> = emptyList()

    val player = AudioPlayer(app, viewModelScope, settings) { toast(it) }

    private fun str(resId: Int, vararg args: Any): String =
        LocaleHelper.wrapContext(getApplication()).getString(resId, *args)

    init {
        bt.setPreferredKey(settings.preferredBtKey.value)
        bt.startMonitoring()
        cleanupStaleCache()
        recoverInterruptedRecordings()
        viewModelScope.launch {
            combine(
                micSource,
                recorderState.map { it.isActive }.distinctUntilChanged(),
                player.state.map { it.isPlaying }.distinctUntilChanged(),
            ) { src, recActive, playing ->
                src == MicSource.BLUETOOTH && !recActive && !playing
            }.distinctUntilChanged().collect { shouldVerify ->
                bt.setAutoVerifyEnabled(shouldVerify)
            }
        }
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
                toast(str(R.string.toast_saved, it.name))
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
        if (source == MicSource.BLUETOOTH && !recorderState.value.isActive && !player.state.value.isPlaying) {
            bt.setAutoVerifyEnabled(enabled = true, retryUnavailable = true)
        }
    }

    fun setPlaybackOutput(output: PlaybackOutput) {
        settings.setPlaybackOutput(output)
        player.setPlaybackOutput(output)
    }

    fun togglePlaybackOutput() {
        val next = if (playbackOutput.value == PlaybackOutput.SPEAKER) {
            PlaybackOutput.BLUETOOTH
        } else {
            PlaybackOutput.SPEAKER
        }
        setPlaybackOutput(next)
    }

    fun setAudioQuality(quality: AudioQuality) {
        settings.setAudioQuality(quality)
    }

    fun setBtGain(level: BtGainLevel) {
        settings.setBtGain(level)
    }

    fun setPhoneGain(level: BtGainLevel) {
        settings.setPhoneGain(level)
    }

    fun setVoiceEnhance(enabled: Boolean) {
        settings.setVoiceEnhance(enabled)
    }

    fun setAppLanguage(lang: AppLanguage) {
        settings.setAppLanguage(lang)
    }

    fun setThemeMode(mode: AppThemeMode) {
        settings.setThemeMode(mode)
    }

    fun setOrientation(mode: AppOrientation) {
        settings.setOrientation(mode)
    }

    fun setInterruptAlertSound(enabled: Boolean) = settings.setInterruptAlertSound(enabled)
    fun setInterruptAlertFlash(enabled: Boolean) = settings.setInterruptAlertFlash(enabled)
    fun setLastLanTarget(target: String) = settings.setLastLanTarget(target)

    fun setPendingLanSendPaths(paths: List<String>) {
        pendingLanSendPaths = paths
    }

    fun consumePendingLanSendPaths(): List<String> {
        val list = pendingLanSendPaths
        pendingLanSendPaths = emptyList()
        return list
    }

    fun startLanDiscovery() = lanTransfer.startDiscovery()
    fun stopLanDiscovery() = lanTransfer.stopDiscovery()
    fun startLanReceiving() = lanTransfer.startReceiving()
    fun stopLanReceiving() = lanTransfer.stopReceiving()

    fun verifyLanPeer(host: String, port: Int, onResult: (LanPeer?) -> Unit) {
        viewModelScope.launch {
            onResult(lanTransfer.verifyPeer(host, port))
        }
    }

    fun sendLanFiles(peer: LanPeer, recordings: List<Recording>, onSuccess: () -> Unit = {}) {
        if (recordings.isEmpty() || lanSendJob?.isActive == true) return
        lanSendJob = viewModelScope.launch {
            val result = runCatching {
                lanTransfer.sendFiles(peer.host, peer.port, recordings) { p ->
                    _lanSendProgress.value = p
                }
            }
            _lanSendProgress.value = null
            lanSendJob = null
            result
                .onSuccess { count ->
                    toast(str(R.string.lan_send_success, count, peer.name))
                    onSuccess()
                }
                .onFailure { err ->
                    if (err !is kotlinx.coroutines.CancellationException) {
                        toast(str(R.string.lan_send_failed, err.message ?: ""))
                    }
                }
        }
    }

    fun cancelLanSend() {
        lanSendJob?.cancel()
        lanSendJob = null
        _lanSendProgress.value = null
        toast(str(R.string.lan_send_cancelled))
    }

    fun dismissUpdate() {
        _availableUpdate.value = null
    }

    fun dismissUpdateCheckMessage() {
        _updateCheckMessage.value = null
    }

    fun checkForUpdates(silent: Boolean) {
        if (_checkingUpdate.value) return
        viewModelScope.launch {
            _checkingUpdate.value = true
            val result = withContext(Dispatchers.IO) { runCatching { UpdateChecker.fetchLatest() } }
            _checkingUpdate.value = false
            result
                .onSuccess { release ->
                    if (UpdateChecker.isNewer(release.versionName, currentVersion)) {
                        _availableUpdate.value = release
                    } else if (!silent) {
                        _updateCheckMessage.value = str(R.string.update_latest, currentVersion)
                    }
                }
                .onFailure {
                    if (!silent) _updateCheckMessage.value = str(R.string.update_check_failed, it.message ?: "")
                }
        }
    }

    fun downloadAndInstallUpdate(context: Context, release: ReleaseInfo) {
        val url = release.apkUrl ?: return
        if (updateDownloadJob?.isActive == true) return
        val handle = DownloadHandle()
        updateDownloadHandle = handle
        _updateDownload.value = UpdateDownloadState(
            release = release,
            progress = DownloadProgress(
                routeIndex = 1,
                routeCount = 1,
                isMirror = false,
                downloadedBytes = 0L,
                totalBytes = release.apkSize,
            ),
        )
        updateDownloadJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    UpdateChecker.downloadApk(
                        context = context,
                        apkUrl = url,
                        expectedSize = release.apkSize,
                        handle = handle,
                    ) { p ->
                        if (!handle.isCancelled) {
                            _updateDownload.value = UpdateDownloadState(release, p)
                        }
                    }
                }
            }
            _updateDownload.value = null
            updateDownloadHandle = null
            updateDownloadJob = null
            if (handle.isCancelled) return@launch
            result
                .onSuccess { apk ->
                    _availableUpdate.value = null
                    runCatching { UpdateChecker.installApk(context, apk) }
                        .onFailure { toast(str(R.string.update_download_failed, it.message ?: "")) }
                }
                .onFailure { toast(str(R.string.update_download_failed, it.message ?: "")) }
        }
    }

    fun cancelUpdateDownload(silent: Boolean = false) {
        updateDownloadHandle?.cancel()
        updateDownloadHandle = null
        updateDownloadJob?.cancel()
        updateDownloadJob = null
        _updateDownload.value = null
        if (!silent) toast(str(R.string.update_download_cancelled))
    }

    fun setFixedIntro(path: String?) = settings.setFixedIntro(path)
    fun setFixedOutro(path: String?) = settings.setFixedOutro(path)
    fun setUseFixedIntro(enabled: Boolean) = settings.setUseFixedIntro(enabled)
    fun setUseFixedOutro(enabled: Boolean) = settings.setUseFixedOutro(enabled)
    fun setLastChapter(chapter: String) = settings.setLastChapter(chapter)
    fun recordMergeTitle(title: String) = settings.recordMergeTitle(title)
    fun removeRecentMergeTitle(title: String) = settings.removeRecentMergeTitle(title)

    fun selectBtDevice(device: BtMicDevice) {
        settings.setPreferredBtKey(device.key)
        bt.setPreferredKey(device.key)
    }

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
            val snapshot = withContext(Dispatchers.IO) { repo.loadLibrary(exclude) }
            _days.value = snapshot.days
            _rootRecordings.value = snapshot.rootRecordings
        }
    }

    // ---------------- 录音控制 ----------------

    fun startRecording(useBluetooth: Boolean) {
        if (recorderState.value.isActive) return
        player.stop()
        val chosen = if (useBluetooth) bt.state.value.selectedDevice else null
        RecordingService.start(
            context = getApplication(),
            useBluetooth = useBluetooth,
            btDeviceId = chosen?.id ?: -1,
            btDeviceKey = chosen?.key,
        )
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
            toast(str(if (ok) R.string.toast_deleted else R.string.toast_delete_failed))
            refresh()
        }
    }

    fun deleteBatch(recs: List<Recording>, onDone: () -> Unit = {}) {
        if (recs.isEmpty()) return
        recs.forEach { player.stopIf(it.file) }
        viewModelScope.launch {
            _busy.value = str(R.string.busy_deleting, recs.size)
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
            toast(str(R.string.toast_deleted_batch, count))
            refresh()
            onDone()
        }
    }

    fun deleteDays(groups: List<DayGroup>, onDone: () -> Unit = {}) {
        val recs = groups.flatMap { it.recordings }
        if (recs.isEmpty()) return
        recs.forEach { player.stopIf(it.file) }
        viewModelScope.launch {
            _busy.value = str(R.string.busy_deleting_days, groups.size)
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
            toast(str(R.string.toast_deleted_days, groups.size, count))
            refresh()
            onDone()
        }
    }

    fun convertBatchToM4a(recs: List<Recording>, onDone: () -> Unit = {}) {
        val wavs = recs.filter { !it.isM4a }
        if (wavs.isEmpty()) {
            toast(str(R.string.toast_all_already_m4a))
            return
        }
        viewModelScope.launch {
            _busy.value = str(R.string.busy_converting_m4a)
            val (okCount, failCount) = withContext(Dispatchers.IO) {
                var ok = 0
                var fail = 0
                wavs.forEachIndexed { idx, rec ->
                    _busy.value = str(R.string.busy_converting_batch, idx + 1, wavs.size)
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
            toast(
                if (failCount == 0) str(R.string.toast_converted_batch_ok, okCount)
                else str(R.string.toast_converted_batch_partial, okCount, failCount)
            )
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
        context.startActivity(Intent.createChooser(intent, str(R.string.share_batch_title, recs.size)))
    }

    fun rename(rec: Recording, newName: String) {
        player.stopIf(rec.file)
        viewModelScope.launch {
            val newFile = withContext(Dispatchers.IO) { repo.rename(rec, newName) }
            if (newFile != null) settings.replacePath(rec.path, newFile.absolutePath)
            toast(str(if (newFile != null) R.string.toast_renamed else R.string.toast_rename_failed))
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
            _busy.value = str(R.string.busy_converting_m4a)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val dst = repo.uniqueFile(rec.file.parentFile!!, rec.name, "m4a")
                    AacCodec.wavToM4a(rec.file, dst, bitrate = targetBitrateFor(rec.file)) { p ->
                        _busy.value = str(R.string.busy_converting_m4a_pct, (p * 100).toInt())
                    }
                    dst
                }
            }
            _busy.value = null
            result
                .onSuccess {
                    repo.notifyMediaScanner(it)
                    toast(str(R.string.toast_converted_one, it.name))
                    refresh()
                }
                .onFailure { toast(str(R.string.toast_convert_failed, it.message ?: "")) }
        }
    }

    fun share(context: Context, rec: Recording) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", rec.file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (rec.isM4a) "audio/mp4" else "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, str(R.string.share_one_title)))
    }

    // ---------------- 剪裁 ----------------

    fun trim(src: File, startMs: Long, endMs: Long, overwrite: Boolean, gainDb: Float = 0f, onDone: () -> Unit) {
        if (endMs - startMs < 100) {
            toast(str(R.string.toast_trim_too_short))
            return
        }
        player.stop()
        val srcIsM4a = src.extension.equals("m4a", ignoreCase = true)
        val targetFormat = if (overwrite) {
            if (srcIsM4a) SaveFormat.M4A else SaveFormat.WAV
        } else {
            saveFormat.value
        }
        val trimSuffix = str(R.string.default_trim_suffix)
        val linearGain = if (gainDb > 0.05f) AudioGain.dbToLinear(gainDb) else 1.0f
        viewModelScope.launch {
            _busy.value = str(R.string.busy_trimming)
            val result = withContext(Dispatchers.IO) {
                val temps = mutableListOf<File>()
                runCatching {
                    // 无增益时 M4A → M4A 直接走无损高速包拷贝，无需解码/重编码，长音频秒剪
                    if (linearGain == 1.0f && srcIsM4a && targetFormat == SaveFormat.M4A) {
                        _busy.value = str(R.string.busy_trimming)
                        if (overwrite) {
                            val tmpM4a = File(src.parentFile, src.name + ".tmp").also { temps += it }
                            AacCodec.trimM4aFast(src, tmpM4a, startMs, endMs)
                            if (!tmpM4a.renameTo(src)) throw IOException("Failed to overwrite file")
                            src
                        } else {
                            val dst = repo.uniqueFile(src.parentFile!!, src.nameWithoutExtension + trimSuffix, "m4a")
                            AacCodec.trimM4aFast(src, dst, startMs, endMs)
                            dst
                        }
                    } else {
                        val cacheDir = getApplication<Application>().cacheDir
                        val wavSrc = if (srcIsM4a) {
                            _busy.value = str(R.string.busy_decoding)
                            File.createTempFile("trim_dec_", ".wav", cacheDir).also {
                                temps += it
                                AacCodec.decodeToWav(src, it)
                            }
                        } else src

                        _busy.value = str(R.string.busy_trimming)
                        when {
                            overwrite && targetFormat == SaveFormat.WAV -> {
                                val tmp = File(src.parentFile, src.name + ".tmp").also { temps += it }
                                WavFile.trim(wavSrc, tmp, startMs, endMs, gain = linearGain)
                                if (!tmp.renameTo(src)) throw IOException("Failed to overwrite file")
                                src
                            }
                            overwrite && targetFormat == SaveFormat.M4A -> {
                                val trimmedWav = File.createTempFile("trim_out_", ".wav", cacheDir).also { temps += it }
                                WavFile.trim(wavSrc, trimmedWav, startMs, endMs, gain = linearGain)
                                _busy.value = str(R.string.busy_encoding_m4a)
                                val tmpM4a = File(src.parentFile, src.name + ".tmp").also { temps += it }
                                AacCodec.wavToM4a(trimmedWav, tmpM4a, bitrate = targetBitrateFor(trimmedWav)) { p ->
                                    _busy.value = str(R.string.busy_encoding_m4a_pct, (p * 100).toInt())
                                }
                                if (!tmpM4a.renameTo(src)) throw IOException("Failed to overwrite file")
                                src
                            }
                            targetFormat == SaveFormat.WAV -> {
                                val dst = repo.uniqueFile(src.parentFile!!, src.nameWithoutExtension + trimSuffix, "wav")
                                WavFile.trim(wavSrc, dst, startMs, endMs, gain = linearGain)
                                dst
                            }
                            else -> {
                                val trimmedWav = File.createTempFile("trim_out_", ".wav", cacheDir).also { temps += it }
                                WavFile.trim(wavSrc, trimmedWav, startMs, endMs, gain = linearGain)
                                _busy.value = str(R.string.busy_encoding_m4a)
                                val dst = repo.uniqueFile(src.parentFile!!, src.nameWithoutExtension + trimSuffix, "m4a")
                                AacCodec.wavToM4a(trimmedWav, dst, bitrate = targetBitrateFor(trimmedWav)) { p ->
                                    _busy.value = str(R.string.busy_encoding_m4a_pct, (p * 100).toInt())
                                }
                                dst
                            }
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
                    toast(str(R.string.toast_saved, it.name))
                    refresh()
                    onDone()
                }
                .onFailure { toast(str(R.string.toast_trim_failed, it.message ?: "")) }
        }
    }

    // ---------------- 拼接 ----------------

    fun concat(files: List<File>, outputName: String, onDone: () -> Unit) {
        if (files.size < 2) {
            toast(str(R.string.toast_concat_need_two))
            return
        }
        player.stop()
        val targetFormat = saveFormat.value
        val mergePrefix = str(R.string.default_merge_prefix)
        viewModelScope.launch {
            _busy.value = str(R.string.busy_preparing_merge)
            val result = withContext(Dispatchers.IO) {
                val temps = mutableListOf<File>()
                runCatching {
                    val name = outputName.ifBlank {
                        mergePrefix + LocalTime.now().format(DateTimeFormatter.ofPattern("HHmmss"))
                    }
                    // 若全部是参数一致的 M4A 且目标格式为 M4A，直接走无损包直拼，省去解码与重编码
                    if (targetFormat == SaveFormat.M4A && files.all { it.extension.equals("m4a", ignoreCase = true) }) {
                        val fastDst = repo.uniqueFile(repo.dayDir(LocalDate.now()), name, "m4a")
                        val fastDurations = AacCodec.concatM4aFast(files, fastDst) { p ->
                            _busy.value = str(R.string.busy_merging_pct, (p * 100).toInt())
                        }
                        if (fastDurations != null) {
                            var cursorMs = 0L
                            val chapters = files.mapIndexed { idx, orig ->
                                val durMs = fastDurations[idx]
                                AudioChapter(
                                    title = orig.nameWithoutExtension,
                                    startMs = cursorMs,
                                    durationMs = durMs,
                                ).also { cursorMs += durMs }
                            }
                            _busy.value = str(R.string.busy_writing_chapters)
                            Mp4Chapters.writeChapters(fastDst, chapters)
                            return@runCatching fastDst
                        }
                    }

                    val cacheDir = getApplication<Application>().cacheDir
                    val wavSources = files.mapIndexed { idx, f ->
                        if (f.extension.equals("wav", ignoreCase = true)) {
                            f
                        } else {
                            _busy.value = str(R.string.busy_decoding_item, idx + 1, files.size)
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
                    if (targetFormat == SaveFormat.WAV) {
                        val dst = repo.uniqueFile(repo.dayDir(LocalDate.now()), name, "wav")
                        WavFile.concat(wavSources, dst) { p -> _busy.value = str(R.string.busy_merging_pct, (p * 100).toInt()) }
                        dst
                    } else {
                        val mergedWav = File.createTempFile("concat_out_", ".wav", cacheDir).also { temps += it }
                        WavFile.concat(wavSources, mergedWav) { p -> _busy.value = str(R.string.busy_merging_pct, (p * 100).toInt()) }
                        _busy.value = str(R.string.busy_encoding_m4a)
                        val dst = repo.uniqueFile(repo.dayDir(LocalDate.now()), name, "m4a")
                        AacCodec.wavToM4a(mergedWav, dst, bitrate = targetBitrateFor(mergedWav)) { p ->
                            _busy.value = str(R.string.busy_encoding_m4a_pct, (p * 100).toInt())
                        }
                        _busy.value = str(R.string.busy_writing_chapters)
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
                    toast(str(R.string.toast_concat_done, it.name))
                    refresh()
                    onDone()
                }
                .onFailure { toast(str(R.string.toast_concat_failed, it.message ?: "")) }
        }
    }

    private fun recoverInterruptedRecordings() {
        viewModelScope.launch {
            val activeFile = recorderState.value.file
            val count = withContext(Dispatchers.IO) {
                runCatching { repo.recoverInterruptedRecordings(activeFile) }.getOrDefault(0)
            }
            if (count > 0) {
                toast(str(R.string.toast_recovered_recordings, count))
                refresh()
            }
        }
    }

    private fun cleanupStaleCache() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val cacheDir = getApplication<Application>().cacheDir
                val now = System.currentTimeMillis()
                cacheDir.listFiles()?.forEach { f ->
                    if (!f.isFile) return@forEach
                    val name = f.name
                    val isTempAudio = name.startsWith("trim_dec_") ||
                        name.startsWith("trim_out_") ||
                        name.startsWith("concat_dec_") ||
                        name.startsWith("concat_out_") ||
                        name.endsWith(".part")
                    val isStaleApk = name == "voxfolio_update.apk" && (now - f.lastModified()) > 24 * 60 * 60 * 1000L
                    if (isTempAudio || isStaleApk) f.delete()
                }
            }
        }
    }

    override fun onCleared() {
        updateDownloadHandle?.cancel()
        lanSendJob?.cancel()
        lanTransfer.release()
        player.release()
        super.onCleared()
    }
}
