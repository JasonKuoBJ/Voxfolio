package com.jasonkuo.dailyrecorder.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import com.jasonkuo.dailyrecorder.R
import com.jasonkuo.dailyrecorder.data.LocaleHelper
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

/** 简单的播放器封装，支持区间播放（用于剪裁试听）。必须在主线程调用。 */
class AudioPlayer(
    context: Context,
    private val scope: CoroutineScope,
    private val onError: (String) -> Unit,
) {
    data class State(
        val file: File? = null,
        val isPlaying: Boolean = false,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
        val speed: Float = 1.0f,
    )

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val focus = AudioFocusHelper(
        context = context,
        gainType = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
        contentType = AudioAttributes.CONTENT_TYPE_MUSIC,
        onLoss = { scope.launch { pause() } },
    )

    private var player: MediaPlayer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var ticker: Job? = null
    private var stopAtMs: Long? = null
    private var currentSpeed: Float = 1.0f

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
        routeToSpeaker(null)
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            applySpeakerDevice(mp)
            FileInputStream(file).use { fis ->
                mp.setDataSource(fis.fd)
            }
            mp.prepare()
            applySpeakerDevice(mp)
            if (startMs > 0) mp.seekTo(startMs, MediaPlayer.SEEK_CLOSEST)
            mp.setOnCompletionListener { stop() }
            mp.setOnErrorListener { _, _, _ ->
                stop()
                true
            }
            focus.request()
            mp.start()
            applySpeakerDevice(mp)
            applyPreviewGain(mp, gainDb)
            if (currentSpeed != 1.0f) {
                runCatching { mp.playbackParams = mp.playbackParams.setSpeed(currentSpeed) }
            }
        } catch (e: Exception) {
            mp.release()
            onError(LocaleHelper.wrapContext(appContext).getString(R.string.toast_play_failed, e.message ?: file.name))
            return
        }
        player = mp
        stopAtMs = endMs
        _state.value = State(file, true, startMs, mp.duration.toLong(), currentSpeed)
        startTicker()
    }

    fun setPreviewGainDb(gainDb: Float) {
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
            enhancer.setTargetGain((gainDb * 100f).toInt().coerceIn(0, 2400))
            enhancer.enabled = true
        }
    }

    fun pause() {
        player?.let { if (it.isPlaying) it.pause() }
        focus.abandon()
        ticker?.cancel()
        _state.update { it.copy(isPlaying = false) }
    }

    fun resume() {
        val mp = player ?: return
        routeToSpeaker(mp)
        focus.request()
        mp.start()
        applySpeakerDevice(mp)
        if (currentSpeed != 1.0f) {
            runCatching { mp.playbackParams = mp.playbackParams.setSpeed(currentSpeed) }
        }
        _state.update { it.copy(isPlaying = true) }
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
        _state.value = State(speed = currentSpeed)
    }

    fun stopIf(file: File) {
        if (_state.value.file == file) stop()
    }

    @Suppress("DEPRECATION")
    private fun routeToSpeaker(mp: MediaPlayer?) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                audioManager.isBluetoothScoOn = false
                audioManager.stopBluetoothSco()
                audioManager.isSpeakerphoneOn = true
            }
            if (audioManager.mode != AudioManager.MODE_NORMAL) {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
        if (mp != null) applySpeakerDevice(mp)
    }

    private fun applySpeakerDevice(mp: MediaPlayer) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        runCatching {
            val speaker = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (speaker != null) {
                mp.setPreferredDevice(speaker)
            }
        }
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
