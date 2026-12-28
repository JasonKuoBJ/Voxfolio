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
import android.view.KeyEvent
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
import kotlin.math.pow

/**
 * 录音回放与剪裁试听播放器（必须在主线程调用）：
 * 1. 支持「本机扬声器 / 蓝牙设备」播放通道选择，播放时自动切换到指定的声音频道；
 * 2. 连接蓝牙耳机时若用户选择「本机扬声器」，先通过系统 MediaRouter 切换媒体输出路由以释放扬声器原生音量控制；
 *    对于锁定 STREAM_MUSIC 到蓝牙音量的定制 ROM，自动接管物理音量 +/- 键做平滑对数音量与增益调节，彻底解决扬声器无法调音量的问题。
 */
class AudioPlayer(
    context: Context,
    private val scope: CoroutineScope,
    private val settings: AppSettings,
    private val onError: (String) -> Unit,
) {
    companion object {
        @Volatile
        private var activeInstance: AudioPlayer? = null

        fun dispatchHardwareVolumeKey(keyCode: Int, action: Int): Boolean {
            val inst = activeInstance ?: return false
            return inst.onHardwareVolumeKey(keyCode, action)
        }
    }

    data class State(
        val file: File? = null,
        val isPlaying: Boolean = false,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        val speed: Float = 1.0f,
        val output: PlaybackOutput = PlaybackOutput.SPEAKER,
        val btOutputConnected: Boolean = false,
        val speakerVolumeOverlayPct: Int? = null,
    )

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mediaRouter = appContext.getSystemService(Context.MEDIA_ROUTER_SERVICE) as? MediaRouter
    private val mediaAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private var currentOutput: PlaybackOutput = settings.playbackOutput.value
    private var speakerVolStep: Int = settings.readSpeakerSwVolumeStep()
    private var currentPreviewGainDb: Float = 0f
    private var currentSpeed: Float = 1.0f
    private var overrodeMediaRouterToSpeaker = false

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
    private var volumeOverlayJob: Job? = null
    private var stopAtMs: Long? = null

    private val outputDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = onOutputDevicesChanged()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = onOutputDevicesChanged()
    }

    init {
        activeInstance = this
        audioManager.registerAudioDeviceCallback(outputDeviceCallback, Handler(Looper.getMainLooper()))
    }

    private fun onOutputDevicesChanged() {
        val btAvail = findBluetoothPlaybackOutput() != null
        _state.update { it.copy(btOutputConnected = btAvail) }
        val mp = player
        if (mp != null && _state.value.isPlaying) {
            applyOutputRoute(mp, currentOutput)
            applyVolumeAndGain(mp)
        }
    }

    fun setPlaybackOutput(output: PlaybackOutput) {
        currentOutput = output
        _state.update { it.copy(output = output) }
        val mp = player
        if (mp != null) {
            if (_state.value.isPlaying) {
                applyOutputRoute(mp, output)
                applyVolumeAndGain(mp)
            } else if (output == PlaybackOutput.BLUETOOTH) {
                restoreMediaRouterIfOverridden()
            }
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
        prepareAudioEnvironment(currentOutput)
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(mediaAttributes)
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
            focus.request()
            mp.start()
            applyOutputRoute(mp, currentOutput)
            applyVolumeAndGain(mp)
            if (currentSpeed != 1.0f) {
                runCatching { mp.playbackParams = mp.playbackParams.setSpeed(currentSpeed) }
            }
        } catch (e: Exception) {
            mp.release()
            restoreMediaRouterIfOverridden()
            onError(LocaleHelper.wrapContext(appContext).getString(R.string.toast_play_failed, e.message ?: file.name))
            return
        }
        player = mp
        activeInstance = this
        stopAtMs = endMs
        _state.value = State(
            file = file,
            isPlaying = true,
            positionMs = startMs,
            durationMs = mp.duration.toLong(),
            speed = currentSpeed,
            output = currentOutput,
            btOutputConnected = findBluetoothPlaybackOutput() != null,
        )
        startTicker()
    }

    fun setPreviewGainDb(gainDb: Float) {
        currentPreviewGainDb = gainDb
        val mp = player ?: return
        applyVolumeAndGain(mp)
    }

    fun pause() {
        player?.let { if (it.isPlaying) it.pause() }
        focus.abandon()
        ticker?.cancel()
        restoreMediaRouterIfOverridden()
        _state.update { it.copy(isPlaying = false, speakerVolumeOverlayPct = null) }
    }

    fun resume() {
        val mp = player ?: return
        currentOutput = settings.playbackOutput.value
        prepareAudioEnvironment(currentOutput)
        focus.request()
        mp.start()
        applyOutputRoute(mp, currentOutput)
        applyVolumeAndGain(mp)
        if (currentSpeed != 1.0f) {
            runCatching { mp.playbackParams = mp.playbackParams.setSpeed(currentSpeed) }
        }
        _state.update {
            it.copy(
                isPlaying = true,
                output = currentOutput,
                btOutputConnected = findBluetoothPlaybackOutput() != null,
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
        volumeOverlayJob?.cancel()
        volumeOverlayJob = null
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
        restoreMediaRouterIfOverridden()
        _state.value = State(
            speed = currentSpeed,
            output = currentOutput,
            btOutputConnected = findBluetoothPlaybackOutput() != null,
        )
    }

    fun stopIf(file: File) {
        if (_state.value.file == file) stop()
    }

    fun release() {
        stop()
        runCatching { audioManager.unregisterAudioDeviceCallback(outputDeviceCallback) }
        if (activeInstance === this) activeInstance = null
    }

    private fun onHardwareVolumeKey(keyCode: Int, action: Int): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return false
        }
        val mp = player ?: return false
        if (!_state.value.isPlaying || currentOutput != PlaybackOutput.SPEAKER) {
            return false
        }
        // 仅当蓝牙耳机已连接且系统仍将物理媒体音量键绑定在蓝牙 A2DP 上时才接管按键
        if (!isSystemMediaVolumeBoundToBluetooth()) {
            return false
        }
        if (action == KeyEvent.ACTION_DOWN) {
            val delta = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) 1 else -1
            speakerVolStep = (speakerVolStep + delta).coerceIn(0, 15)
            settings.setSpeakerSwVolumeStep(speakerVolStep)
            applyVolumeAndGain(mp)
            val pct = (speakerVolStep * 100 + 7) / 15
            _state.update { it.copy(speakerVolumeOverlayPct = pct) }
            volumeOverlayJob?.cancel()
            volumeOverlayJob = scope.launch {
                delay(1_600)
                _state.update { it.copy(speakerVolumeOverlayPct = null) }
            }
        }
        return true
    }

    private fun applyVolumeAndGain(mp: MediaPlayer) {
        val useSwSpeakerCurve = currentOutput == PlaybackOutput.SPEAKER && isSystemMediaVolumeBoundToBluetooth()
        val (linearVol, extraBoostDb) = if (!useSwSpeakerCurve) {
            1.0f to 0f
        } else {
            when {
                speakerVolStep <= 0 -> 0f to 0f
                speakerVolStep <= 12 -> {
                    val v = 10f.pow((speakerVolStep - 12) * 2.6f / 20f).coerceIn(0f, 1f)
                    v to 0f
                }
                else -> 1.0f to ((speakerVolStep - 12) * 3.5f)
            }
        }
        runCatching { mp.setVolume(linearVol, linearVol) }

        val totalGainDb = (currentPreviewGainDb + extraBoostDb).coerceAtLeast(0f)
        runCatching {
            if (totalGainDb <= 0.05f) {
                loudnessEnhancer?.enabled = false
                loudnessEnhancer?.release()
                loudnessEnhancer = null
                return
            }
            val enhancer = loudnessEnhancer ?: LoudnessEnhancer(mp.audioSessionId).also {
                loudnessEnhancer = it
            }
            enhancer.setTargetGain((totalGainDb * 100f).toInt().coerceIn(0, 3500))
            enhancer.enabled = true
        }
    }

    @Suppress("DEPRECATION")
    private fun prepareAudioEnvironment(output: PlaybackOutput) {
        if (!RecordingService.state.value.isActive) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    audioManager.clearCommunicationDevice()
                } else {
                    audioManager.isBluetoothScoOn = false
                    audioManager.stopBluetoothSco()
                    audioManager.isSpeakerphoneOn = (output == PlaybackOutput.SPEAKER && Build.VERSION.SDK_INT < Build.VERSION_CODES.P)
                }
                if (audioManager.mode != AudioManager.MODE_NORMAL) {
                    audioManager.mode = AudioManager.MODE_NORMAL
                }
            }
        }
        switchMediaRouterChannel(toSpeaker = output == PlaybackOutput.SPEAKER)
    }

    private fun applyOutputRoute(mp: MediaPlayer, output: PlaybackOutput) {
        prepareAudioEnvironment(output)
        applyPreferredOutputDevice(mp, output)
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

    private fun restoreMediaRouterIfOverridden() {
        if (!overrodeMediaRouterToSpeaker) return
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
