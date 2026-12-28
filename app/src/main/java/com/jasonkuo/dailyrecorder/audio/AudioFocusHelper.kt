package com.jasonkuo.dailyrecorder.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * 系统音频焦点管理（minSdk 26+）：
 * 开始录音或播放时自动暂停手机中正在播放的音乐/播客，结束时释放焦点。
 */
class AudioFocusHelper(
    context: Context,
    private val gainType: Int,
    private val contentType: Int = AudioAttributes.CONTENT_TYPE_SPEECH,
    private val usage: Int = AudioAttributes.USAGE_MEDIA,
    private val onLoss: () -> Unit = {},
) {
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var activeRequest: AudioFocusRequest? = null

    fun request(
        usageOverride: Int = usage,
        gainTypeOverride: Int = gainType,
        contentTypeOverride: Int = contentType,
    ): Boolean {
        abandon()
        val attrs = AudioAttributes.Builder()
            .setUsage(usageOverride)
            .setContentType(contentTypeOverride)
            .build()
        val req = AudioFocusRequest.Builder(gainTypeOverride)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                ) {
                    onLoss()
                }
            }
            .build()
        val granted = audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) activeRequest = req
        return granted
    }

    fun abandon() {
        activeRequest?.let {
            try { audioManager.abandonAudioFocusRequest(it) } catch (_: Exception) {}
        }
        activeRequest = null
    }
}
