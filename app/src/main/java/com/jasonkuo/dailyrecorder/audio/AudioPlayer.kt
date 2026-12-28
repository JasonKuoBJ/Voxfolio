package com.jasonkuo.dailyrecorder.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRouter
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.data.AppSettings
import com.jasonkuo.dailyrecorder.data.LocaleHelper
import com.jasonkuo.dailyrecorder.data.PlaybackOutput
import com.jasonkuo.dailyrecorder.service.RecordingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream

/**
 * 录音回放与剪裁试听播放器（必须在主线程调用）：
 * 1. 支持「本机扬声器 / 蓝牙音频」播放设备切换，播放时自动切换到指定的声音频道；
 * 2. 当蓝牙耳机已连接且用户选择「本机扬声器」外放时：
 *    - 若系统支持通过 MediaRouter 切换媒体通道至扬声器，直接走原生媒体音量（STREAM_MUSIC）；
 *    - 若定制 ROM 将 STREAM_MUSIC 媒体音量锁定在蓝牙 A2DP 上，则自动切入系统扬声器通信通道
 *      （MODE_IN_COMMUNICATION + setCommunicationDevice(SPEAKER) + USAGE_VOICE_COMMUNICATION），
 *      使物理音量 +/- 键直接调节安卓系统原生扬声器音量（弹出系统音量条，而非 App 内部假调音）；
 *    - 暂停或停止时自动释放通信通道，恢复其他应用的蓝牙播放。
 */
class AudioPlayer(
    context: Context,
    private val scope: CoroutineScope,
    private val settings: AppSettings,
    private val onError: (String) -> Unit,
) {
    data class State(
        val file: File? = null,
        val isPlaying: Boolean = false,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        val speed: Float = 1.0f,
        val output: PlaybackOutput = PlaybackOutput.SPEAKER,
        val btOutputConnected: Boolean = false,
        val volumeControlStream: Int = AudioManager.USE_DEFAULT_STREAM_TYPE,
    )

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mediaRouter = appContext.getSystemService(Context.MEDIA_ROUTER_SERVICE) as? MediaRouter

    private val mediaAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val speakerCommAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private var currentOutput: PlaybackOutput = settings.playbackOutput.value
    private var currentPreviewGainDb: Float = 0f
    private var currentSpeed: Float = 1.0f
    private var overrodeMediaRouterToSpeaker = false
    private var usingSpeakerCommChannel = false

    private val _state = MutableStateFlow(
        State(
            output = currentOutput,
            btOutputConnected = findBluetoothPlaybackOutput() != null,
        )
    )
    val state: StateFlow<State> = _state.asStateFlow()

    private val focus = AudioFocusHelper(
        context = context,
        gainType = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
        contentType = AudioAttributes.CONTENT_TYPE_MUSIC,
        usage = AudioAttributes.USAGE_MEDIA,
        onLoss = { scope.launch { pause() } },
    )

    private var player: MediaPlayer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var ticker: Job? = null
    private var stopAtMs: Long? = null

    private val outputDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = onOutputDevicesChanged()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = onOutputDevicesChanged()
    }

    init {
        audioManager.registerAudioDeviceCallback(outputDeviceCallback, Handler(Looper.getMainLooper()))
    }

    private fun onOutputDevicesChanged() {
        val btAvail = findBluetoothPlaybackOutput() != null
        _state.update { it.copy(btOutputConnected = btAvail) }
        val st = _state.value
        val curFile = st.file
        if (player != null && st.isPlaying && curFile != null) {
            val needComm = shouldUseSpeakerCommChannel(currentOutput)
            if (needComm != usingSpeakerCommChannel) {
                play(curFile, startMs = st.positionMs, endMs = stopAtMs, gainDb = currentPreviewGainDb)
            } else {
                player?.let { applyPreferredOutputDevice(it, currentOutput) }
            }
        }
    }

    fun setPlaybackOutput(output: PlaybackOutput) {
        if (currentOutput == output) return
        currentOutput = output
        _state.update { it.copy(output = output) }
        val st = _state.value
        val curFile = st.file
        if (player != null && st.isPlaying && curFile != null) {
            // 播放中切换扬声器/蓝牙时，无缝在当前进度重建通道以确保 AudioAttributes 与系统音量流同步切换
            play(curFile, startMs = st.positionMs, endMs = stopAtMs, gainDb = currentPreviewGainDb)
        } else if (output == PlaybackOutput.BLUETOOTH) {
            releaseRoutingOverrides()
        }
    }

    fun toggle(file: File) {
        val s = _state.value
        if (player != null && s.file == file) {
            if (s.isPlaying) pause() else resume()
        } else {
            play(file)
        }
    }

    fun play(file: File, startMs: Long = 0, endMs: Long? = null, gainDb: Float = 0f) {
        stop()
        currentPreviewGainDb = gainDb
        currentOutput = settings.playbackOutput.value
        val useSpeakerComm = prepareOutputChannel(currentOutput)
        val attrs = if (useSpeakerComm) speakerCommAttributes else mediaAttributes
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(attrs)
            applyPreferredOutputDevice(mp, currentOutput)
            FileInputStream(file).use { fis ->
                mp.setDataSource(fis.fd)
            }
            mp.prepare()
            applyPreferredOutputDevice(mp, currentOutput)
            if (startMs > 0) mp.seekTo(startMs, MediaPlayer.SEEK_CLOSEST)
            mp.setOnCompletionListener { stop() }
            mp.setOnErrorListener { _, _, _ ->
                stop()
                true
            }
            if (useSpeakerComm) {
                focus.request(
                    usageOverride = AudioAttributes.USAGE_VOICE_COMMUNICATION,
                    gainTypeOverride = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                    contentTypeOverride = AudioAttributes.CONTENT_TYPE_SPEECH,
                )
            } else {
                focus.request(
                    usageOverride = AudioAttributes.USAGE_MEDIA,
                    gainTypeOverride = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                    contentTypeOverride = AudioAttributes.CONTENT_TYPE_MUSIC,
                )
            }
            mp.start()
            applyPreferredOutputDevice(mp, currentOutput)
            applyPreviewGain(mp, gainDb)
            if (currentSpeed != 1.0f) {
                runCatching { mp.playbackParams = mp.playbackParams.setSpeed(currentSpeed) }
            }
        } catch (e: Exception) {
            mp.release()
            releaseRoutingOverrides()
            onError(LocaleHelper.wrapContext(appContext).getString(R.string.toast_play_failed, e.message ?: file.name))
            return
        }
        player = mp
        stopAtMs = endMs
        val volStream = if (useSpeakerComm) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
        _state.value = State(
            file = file,
            isPlaying = true,
            positionMs = startMs,
            durationMs = mp.duration.toLong(),
            speed = currentSpeed,
            output = currentOutput,
            btOutputConnected = findBluetoothPlaybackOutput() != null,
            volumeControlStream = volStream,
        )
        startTicker()
    }

    fun setPreviewGainDb(gainDb: Float) {
        currentPreviewGainDb = gainDb
        val mp = player ?: return
        applyPreviewGain(mp, gainDb)
    }

    private fun applyPreviewGain(mp: MediaPlayer, gainDb: Float) {
        runCatching {
            if (gainDb <= 0.05f) {
                loudnessEnhancer?.enabled = false
                loudnessEnhancer?.release()
                loudnessEnhancer = null
                return
            }
            val enhancer = loudnessEnhancer ?: LoudnessEnhancer(mp.audioSessionId).also {
                loudnessEnhancer = it
            }
            enhancer.setTargetGain((gainDb * 100f).toInt().coerceIn(0, 3000))
            enhancer.enabled = true
        }
    }

    fun pause() {
        player?.let { if (it.isPlaying) it.pause() }
        focus.abandon()
        ticker?.cancel()
        releaseRoutingOverrides()
        _state.update {
            it.copy(
                isPlaying = false,
                volumeControlStream = AudioManager.USE_DEFAULT_STREAM_TYPE,
            )
        }
    }

    fun resume() {
        val mp = player ?: return
        val st = _state.value
        val curFile = st.file
        currentOutput = settings.playbackOutput.value
        val needComm = shouldUseSpeakerCommChannel(currentOutput)
        if (curFile != null && needComm != usingSpeakerCommChannel) {
            play(curFile, startMs = st.positionMs, endMs = stopAtMs, gainDb = currentPreviewGainDb)
            return
        }
        val useSpeakerComm = prepareOutputChannel(currentOutput)
        if (useSpeakerComm != usingSpeakerCommChannel && curFile != null) {
            play(curFile, startMs = st.positionMs, endMs = stopAtMs, gainDb = currentPreviewGainDb)
            return
        }
        if (useSpeakerComm) {
            focus.request(
                usageOverride = AudioAttributes.USAGE_VOICE_COMMUNICATION,
                gainTypeOverride = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                contentTypeOverride = AudioAttributes.CONTENT_TYPE_SPEECH,
            )
        } else {
            focus.request(
                usageOverride = AudioAttributes.USAGE_MEDIA,
                gainTypeOverride = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                contentTypeOverride = AudioAttributes.CONTENT_TYPE_MUSIC,
            )
        }
        mp.start()
        applyPreferredOutputDevice(mp, currentOutput)
        if (currentSpeed != 1.0f) {
            runCatching { mp.playbackParams = mp.playbackParams.setSpeed(currentSpeed) }
        }
        val volStream = if (useSpeakerComm) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
        _state.update {
            it.copy(
                isPlaying = true,
                output = currentOutput,
                btOutputConnected = findBluetoothPlaybackOutput() != null,
                volumeControlStream = volStream,
            )
        }
        startTicker()
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.5f)
        currentSpeed = clamped
        player?.let { mp ->
            if (mp.isPlaying) {
                runCatching { mp.playbackParams = mp.playbackParams.setSpeed(clamped) }
            }
        }
        _state.update { it.copy(speed = clamped) }
    }

    fun seekBy(deltaMs: Long) {
        val s = _state.value
        if (player == null || s.durationMs <= 0L) return
        seekTo((s.positionMs + deltaMs).coerceIn(0L, s.durationMs))
    }

    fun seekTo(ms: Long) {
        val mp = player ?: return
        val clamped = ms.coerceIn(0L, _state.value.durationMs.coerceAtLeast(0L))
        mp.seekTo(clamped, MediaPlayer.SEEK_CLOSEST)
        _state.update { it.copy(positionMs = clamped) }
    }

    fun stop() {
        ticker?.cancel()
        ticker = null
        focus.abandon()
        loudnessEnhancer?.let {
            runCatching { it.enabled = false }
            runCatching { it.release() }
        }
        loudnessEnhancer = null
        player?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        player = null
        stopAtMs = null
        currentPreviewGainDb = 0f
        releaseRoutingOverrides()
        _state.value = State(
            speed = currentSpeed,
            output = currentOutput,
            btOutputConnected = findBluetoothPlaybackOutput() != null,
            volumeControlStream = AudioManager.USE_DEFAULT_STREAM_TYPE,
        )
    }

    fun stopIf(file: File) {
        if (_state.value.file == file) stop()
    }

    fun release() {
        stop()
        runCatching { audioManager.unregisterAudioDeviceCallback(outputDeviceCallback) }
    }

    /**
     * 准备目标播放通道，返回是否需要走扬声器通信通道（STREAM_VOICE_CALL）以获得系统原生扬声器音量调节。
     */
    @Suppress("DEPRECATION")
    private fun prepareOutputChannel(output: PlaybackOutput): Boolean {
        if (output == PlaybackOutput.BLUETOOTH) {
            releaseCommunicationModeIfIdle()
            switchMediaRouterChannel(toSpeaker = false)
            usingSpeakerCommChannel = false
            return false
        }

        // 目标为「本机扬声器」：先尝试通过 MediaRouter 切换媒体通道
        releaseCommunicationModeIfIdle()
        switchMediaRouterChannel(toSpeaker = true)

        if (!isSystemMediaVolumeBoundToBluetooth()) {
            usingSpeakerCommChannel = false
            return false
        }

        // 蓝牙耳机已连接且系统将 STREAM_MUSIC 绑定在蓝牙 A2DP 上：
        // 切入系统扬声器通信通道，使物理音量键直接调节系统原生扬声器音量
        if (!RecordingService.state.value.isActive) {
            runCatching {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val commSpeaker = audioManager.availableCommunicationDevices
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (commSpeaker != null) {
                        audioManager.setCommunicationDevice(commSpeaker)
                    }
                } else {
                    audioManager.isBluetoothScoOn = false
                    audioManager.stopBluetoothSco()
                    audioManager.isSpeakerphoneOn = true
                }
            }
        }
        usingSpeakerCommChannel = true
        return true
    }

    private fun shouldUseSpeakerCommChannel(output: PlaybackOutput): Boolean =
        output == PlaybackOutput.SPEAKER && isSystemMediaVolumeBoundToBluetooth()

    @Suppress("DEPRECATION")
    private fun releaseCommunicationModeIfIdle() {
        if (RecordingService.state.value.isActive) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                audioManager.isBluetoothScoOn = false
                audioManager.stopBluetoothSco()
                audioManager.isSpeakerphoneOn = false
            }
            if (audioManager.mode != AudioManager.MODE_NORMAL) {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
    }

    private fun releaseRoutingOverrides() {
        if (usingSpeakerCommChannel) {
            usingSpeakerCommChannel = false
            releaseCommunicationModeIfIdle()
        }
        if (overrodeMediaRouterToSpeaker) {
            overrodeMediaRouterToSpeaker = false
            val router = mediaRouter ?: return
            runCatching {
                val defaultRoute = router.defaultRoute ?: return
                val btRoute = findBluetoothMediaRoute(router, defaultRoute)
                if (btRoute != null) {
                    router.selectRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO, btRoute)
                }
            }
        }
    }

    private fun applyPreferredOutputDevice(mp: MediaPlayer, output: PlaybackOutput) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        runCatching {
            when (output) {
                PlaybackOutput.SPEAKER -> {
                    findBuiltInSpeaker()?.let { mp.setPreferredDevice(it) }
                }
                PlaybackOutput.BLUETOOTH -> {
                    val btOut = findBluetoothPlaybackOutput()
                    if (btOut != null) {
                        mp.setPreferredDevice(btOut)
                    } else {
                        // 未连接蓝牙输出设备时回落本机扬声器，绝不走听筒
                        findBuiltInSpeaker()?.let { mp.setPreferredDevice(it) }
                    }
                }
            }
        }
    }

    private fun switchMediaRouterChannel(toSpeaker: Boolean) {
        val router = mediaRouter ?: return
        runCatching {
            val defaultRoute = router.defaultRoute ?: return
            if (toSpeaker) {
                val current = router.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
                if (current != null && current != defaultRoute) {
                    router.selectRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO, defaultRoute)
                    overrodeMediaRouterToSpeaker = true
                }
            } else {
                overrodeMediaRouterToSpeaker = false
                val btRoute = findBluetoothMediaRoute(router, defaultRoute)
                if (btRoute != null && router.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO) != btRoute) {
                    router.selectRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO, btRoute)
                }
            }
        }
    }

    private fun findBluetoothMediaRoute(
        router: MediaRouter,
        defaultRoute: MediaRouter.RouteInfo,
    ): MediaRouter.RouteInfo? {
        val count = router.routeCount
        for (i in 0 until count) {
            val r = router.getRouteAt(i) ?: continue
            if (r == defaultRoute || !r.isEnabled) continue
            val supportsLive = (r.supportedTypes and MediaRouter.ROUTE_TYPE_LIVE_AUDIO) != 0
            if (!supportsLive) continue
            if (r.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_BLUETOOTH) return r
        }
        for (i in 0 until count) {
            val r = router.getRouteAt(i) ?: continue
            if (r != defaultRoute && r.isEnabled && (r.supportedTypes and MediaRouter.ROUTE_TYPE_LIVE_AUDIO) != 0) {
                return r
            }
        }
        return null
    }

    private fun isSystemMediaVolumeBoundToBluetooth(): Boolean {
        if (findBluetoothPlaybackOutput() == null) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val routed = runCatching {
                audioManager.getAudioDevicesForAttributes(mediaAttributes)
            }.getOrNull()
            if (routed != null) {
                return routed.any { isBluetoothOutputType(it.type) }
            }
        }
        @Suppress("DEPRECATION")
        if (runCatching { audioManager.isBluetoothA2dpOn }.getOrDefault(false)) {
            return true
        }
        val router = mediaRouter
        val def = router?.defaultRoute
        val sel = router?.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
        return def != null && sel != null && sel != def
    }

    private fun findBuiltInSpeaker(): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

    private fun findBluetoothPlaybackOutput(): AudioDeviceInfo? {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { isBluetoothOutputType(it.type) }
        if (outputs.isEmpty()) return null
        return outputs.minByOrNull { out ->
            when (out.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 0
                else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (out.type == AudioDeviceInfo.TYPE_BLE_HEADSET || out.type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                ) 1 else 2
            }
        }
    }

    private fun isBluetoothOutputType(type: Int): Boolean {
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
        ) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            type == AudioDeviceInfo.TYPE_BLE_BROADCAST
        ) {
            return true
        }
        return false
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                val mp = player ?: break
                val pos = try { mp.currentPosition.toLong() } catch (_: Exception) { break }
                val end = stopAtMs
                if (end != null && pos >= end) {
                    stop()
                    break
                }
                _state.update { it.copy(positionMs = pos) }
                delay(50)
            }
        }
    }
}
