package com.jasonkuo.dailyrecorder.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SaveFormat(val extension: String, val label: String, val description: String) {
    M4A("m4a", "M4A (AAC)", "压缩格式，体积约为 WAV 的 1/4～1/8，兼容性好"),
    WAV("wav", "WAV", "无损原始音质，文件较大（16 kHz 约 1.9 MB/分钟）"),
}

enum class MicSource(val label: String) {
    BLUETOOTH("蓝牙麦克风"),
    PHONE("手机麦克风"),
}

enum class AudioQuality(
    val label: String,
    val stereo: Boolean,
    val m4aBitrateMono: Int,
    val m4aBitrateStereo: Int,
    val summary: String,
) {
    MONO(
        label = "单声道",
        stereo = false,
        m4aBitrateMono = 128_000,
        m4aBitrateStereo = 128_000,
        summary = "单声道 · 手机 48 kHz（约 1.0 MB/分），蓝牙 16 kHz（约 0.5 MB/分）",
    ),
    STEREO(
        label = "双声道",
        stereo = true,
        m4aBitrateMono = 128_000,
        m4aBitrateStereo = 192_000,
        summary = "双声道立体声 · 48 kHz（手机/USB 支持，约 1.4 MB/分；蓝牙自动回落单声道）",
    );

    fun bitrateFor(sampleRate: Int, channels: Int): Int {
        // 蓝牙 8kHz / 16kHz 采样率较低，不需要过高的码率
        val capByRate = (sampleRate * channels * 4).coerceAtLeast(32_000)
        val target = if (channels >= 2) m4aBitrateStereo else m4aBitrateMono
        return minOf(target, capByRate)
    }
}

/** 简单的偏好设置（SharedPreferences）。 */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _saveFormat = MutableStateFlow(readFormat())
    val saveFormat: StateFlow<SaveFormat> = _saveFormat.asStateFlow()

    private val _micSource = MutableStateFlow(readMicSource())
    val micSource: StateFlow<MicSource> = _micSource.asStateFlow()

    private val _audioQuality = MutableStateFlow(readAudioQuality())
    val audioQuality: StateFlow<AudioQuality> = _audioQuality.asStateFlow()

    private val _fixedIntroPath = MutableStateFlow(prefs.getString(KEY_INTRO_PATH, null))
    val fixedIntroPath: StateFlow<String?> = _fixedIntroPath.asStateFlow()

    private val _fixedOutroPath = MutableStateFlow(prefs.getString(KEY_OUTRO_PATH, null))
    val fixedOutroPath: StateFlow<String?> = _fixedOutroPath.asStateFlow()

    private val _useFixedIntro = MutableStateFlow(prefs.getBoolean(KEY_USE_INTRO, true))
    val useFixedIntro: StateFlow<Boolean> = _useFixedIntro.asStateFlow()

    private val _useFixedOutro = MutableStateFlow(prefs.getBoolean(KEY_USE_OUTRO, true))
    val useFixedOutro: StateFlow<Boolean> = _useFixedOutro.asStateFlow()

    private val _lastChapter = MutableStateFlow(prefs.getString(KEY_LAST_CHAPTER, "1") ?: "1")
    val lastChapter: StateFlow<String> = _lastChapter.asStateFlow()

    private val _lastMergedPath = MutableStateFlow(prefs.getString(KEY_LAST_MERGED_PATH, null))
    val lastMergedPath: StateFlow<String?> = _lastMergedPath.asStateFlow()

    fun setSaveFormat(format: SaveFormat) {
        prefs.edit().putString(KEY_FORMAT, format.name).apply()
        _saveFormat.value = format
    }

    fun setMicSource(source: MicSource) {
        prefs.edit().putString(KEY_MIC_SOURCE, source.name).apply()
        _micSource.value = source
    }

    fun setAudioQuality(quality: AudioQuality) {
        prefs.edit().putString(KEY_QUALITY, quality.name).apply()
        _audioQuality.value = quality
    }

    fun setFixedIntro(path: String?) {
        prefs.edit().apply {
            if (path == null) remove(KEY_INTRO_PATH) else putString(KEY_INTRO_PATH, path)
            if (path != null) putBoolean(KEY_USE_INTRO, true)
        }.apply()
        _fixedIntroPath.value = path
        if (path != null) _useFixedIntro.value = true
    }

    fun setFixedOutro(path: String?) {
        prefs.edit().apply {
            if (path == null) remove(KEY_OUTRO_PATH) else putString(KEY_OUTRO_PATH, path)
            if (path != null) putBoolean(KEY_USE_OUTRO, true)
        }.apply()
        _fixedOutroPath.value = path
        if (path != null) _useFixedOutro.value = true
    }

    fun setUseFixedIntro(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_USE_INTRO, enabled).apply()
        _useFixedIntro.value = enabled
    }

    fun setUseFixedOutro(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_USE_OUTRO, enabled).apply()
        _useFixedOutro.value = enabled
    }

    fun setLastChapter(chapter: String) {
        val v = chapter.trim().ifBlank { "1" }
        prefs.edit().putString(KEY_LAST_CHAPTER, v).apply()
        _lastChapter.value = v
    }

    fun setLastMergedPath(path: String?) {
        prefs.edit().apply {
            if (path == null) remove(KEY_LAST_MERGED_PATH) else putString(KEY_LAST_MERGED_PATH, path)
        }.apply()
        _lastMergedPath.value = path
    }

    fun replacePath(oldPath: String, newPath: String?) {
        if (_fixedIntroPath.value == oldPath) setFixedIntro(newPath)
        if (_fixedOutroPath.value == oldPath) setFixedOutro(newPath)
        if (_lastMergedPath.value == oldPath) setLastMergedPath(newPath)
    }

    private fun readFormat(): SaveFormat =
        runCatching { SaveFormat.valueOf(prefs.getString(KEY_FORMAT, SaveFormat.M4A.name)!!) }
            .getOrDefault(SaveFormat.M4A)

    private fun readMicSource(): MicSource =
        runCatching { MicSource.valueOf(prefs.getString(KEY_MIC_SOURCE, MicSource.BLUETOOTH.name)!!) }
            .getOrDefault(MicSource.BLUETOOTH)

    private fun readAudioQuality(): AudioQuality =
        runCatching { AudioQuality.valueOf(prefs.getString(KEY_QUALITY, AudioQuality.MONO.name)!!) }
            .getOrDefault(AudioQuality.MONO)

    companion object {
        private const val KEY_FORMAT = "save_format"
        private const val KEY_MIC_SOURCE = "mic_source"
        private const val KEY_QUALITY = "audio_quality"
        private const val KEY_INTRO_PATH = "fixed_intro_path"
        private const val KEY_OUTRO_PATH = "fixed_outro_path"
        private const val KEY_USE_INTRO = "use_fixed_intro"
        private const val KEY_USE_OUTRO = "use_fixed_outro"
        private const val KEY_LAST_CHAPTER = "last_chapter"
        private const val KEY_LAST_MERGED_PATH = "last_merged_path"

        /** 服务等非 UI 场景直接读取当前值。 */
        fun currentFormat(context: Context): SaveFormat = AppSettings(context).saveFormat.value
        fun currentQuality(context: Context): AudioQuality = AppSettings(context).audioQuality.value
    }
}
