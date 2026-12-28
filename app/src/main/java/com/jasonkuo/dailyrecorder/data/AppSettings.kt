package com.jasonkuo.dailyrecorder.data

import android.content.Context
import androidx.annotation.StringRes
import com.jasonkuo.dailyrecorder.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppLanguage(@StringRes val labelRes: Int) {
    SYSTEM(R.string.lang_system),
    ZH(R.string.lang_zh),
    EN(R.string.lang_en),
}

enum class AppThemeMode(@StringRes val labelRes: Int) {
    SYSTEM(R.string.theme_system),
    LIGHT(R.string.theme_light),
    DARK(R.string.theme_dark),
}

enum class AppOrientation(@StringRes val labelRes: Int) {
    AUTO(R.string.orientation_auto),
    PORTRAIT(R.string.orientation_portrait),
    LANDSCAPE(R.string.orientation_landscape),
}

enum class SaveFormat(val extension: String, @StringRes val labelRes: Int) {
    M4A("m4a", R.string.format_m4a),
    WAV("wav", R.string.format_wav),
}

enum class MicSource(@StringRes val labelRes: Int, @StringRes val chipLabelRes: Int) {
    BLUETOOTH(R.string.mic_bluetooth, R.string.mic_chip_bluetooth),
    PHONE(R.string.mic_phone, R.string.mic_chip_phone),
}

enum class PlaybackOutput(@StringRes val labelRes: Int, @StringRes val chipLabelRes: Int) {
    SPEAKER(R.string.playback_output_speaker, R.string.playback_chip_speaker),
    BLUETOOTH(R.string.playback_output_bluetooth, R.string.playback_chip_bluetooth),
}

enum class BtGainLevel(val db: Int, val linearGain: Float, @StringRes val labelRes: Int) {
    NORMAL(0, 1.0f, R.string.gain_0db),
    BOOST_6(6, 2.0f, R.string.gain_6db),
    BOOST_12(12, 4.0f, R.string.gain_12db),
    BOOST_18(18, 8.0f, R.string.gain_18db),
}

enum class AudioQuality(
    @StringRes val labelRes: Int,
    val stereo: Boolean,
    val m4aBitrateMono: Int,
    val m4aBitrateStereo: Int,
    @StringRes val m4aSummaryRes: Int,
    @StringRes val wavSummaryRes: Int,
) {
    MONO(
        labelRes = R.string.quality_mono,
        stereo = false,
        m4aBitrateMono = 128_000,
        m4aBitrateStereo = 128_000,
        m4aSummaryRes = R.string.quality_mono_summary_m4a,
        wavSummaryRes = R.string.quality_mono_summary_wav,
    ),
    STEREO(
        labelRes = R.string.quality_stereo,
        stereo = true,
        m4aBitrateMono = 128_000,
        m4aBitrateStereo = 192_000,
        m4aSummaryRes = R.string.quality_stereo_summary_m4a,
        wavSummaryRes = R.string.quality_stereo_summary_wav,
    );

    @StringRes
    fun summaryResFor(format: SaveFormat): Int = when (format) {
        SaveFormat.M4A -> m4aSummaryRes
        SaveFormat.WAV -> wavSummaryRes
    }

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

    private val _playbackOutput = MutableStateFlow(readPlaybackOutput())
    val playbackOutput: StateFlow<PlaybackOutput> = _playbackOutput.asStateFlow()

    private val _audioQuality = MutableStateFlow(readAudioQuality())
    val audioQuality: StateFlow<AudioQuality> = _audioQuality.asStateFlow()

    private val _btGain = MutableStateFlow(readBtGain())
    val btGain: StateFlow<BtGainLevel> = _btGain.asStateFlow()

    private val _phoneGain = MutableStateFlow(readPhoneGain())
    val phoneGain: StateFlow<BtGainLevel> = _phoneGain.asStateFlow()

    private val _voiceEnhance = MutableStateFlow(prefs.getBoolean(KEY_VOICE_ENHANCE, true))
    val voiceEnhance: StateFlow<Boolean> = _voiceEnhance.asStateFlow()

    private val _appLanguage = MutableStateFlow(readLanguage())
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    private val _themeMode = MutableStateFlow(readThemeMode())
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    private val _orientation = MutableStateFlow(readOrientation())
    val orientation: StateFlow<AppOrientation> = _orientation.asStateFlow()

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

    private val _lastMergeTitle = MutableStateFlow(prefs.getString(KEY_LAST_MERGE_TITLE, "") ?: "")
    val lastMergeTitle: StateFlow<String> = _lastMergeTitle.asStateFlow()

    private val _recentMergeTitles = MutableStateFlow(readRecentTitles())
    val recentMergeTitles: StateFlow<List<String>> = _recentMergeTitles.asStateFlow()

    private val _lastMergedPath = MutableStateFlow(prefs.getString(KEY_LAST_MERGED_PATH, null))
    val lastMergedPath: StateFlow<String?> = _lastMergedPath.asStateFlow()

    private val _preferredBtKey = MutableStateFlow(prefs.getString(KEY_PREFERRED_BT_KEY, null))
    val preferredBtKey: StateFlow<String?> = _preferredBtKey.asStateFlow()

    private val _interruptAlertSound = MutableStateFlow(prefs.getBoolean(KEY_INTERRUPT_SOUND, true))
    val interruptAlertSound: StateFlow<Boolean> = _interruptAlertSound.asStateFlow()

    private val _interruptAlertFlash = MutableStateFlow(prefs.getBoolean(KEY_INTERRUPT_FLASH, true))
    val interruptAlertFlash: StateFlow<Boolean> = _interruptAlertFlash.asStateFlow()

    private val _lastLanTarget = MutableStateFlow(prefs.getString(KEY_LAST_LAN_TARGET, "") ?: "")
    val lastLanTarget: StateFlow<String> = _lastLanTarget.asStateFlow()

    fun setSaveFormat(format: SaveFormat) {
        prefs.edit().putString(KEY_FORMAT, format.name).apply()
        _saveFormat.value = format
    }

    fun setMicSource(source: MicSource) {
        prefs.edit().putString(KEY_MIC_SOURCE, source.name).apply()
        _micSource.value = source
    }

    fun setPlaybackOutput(output: PlaybackOutput) {
        prefs.edit().putString(KEY_PLAYBACK_OUTPUT, output.name).apply()
        _playbackOutput.value = output
    }

    fun readSpeakerSwVolumeStep(): Int =
        prefs.getInt(KEY_SPEAKER_SW_VOL_STEP, 12).coerceIn(0, 15)

    fun setSpeakerSwVolumeStep(step: Int) {
        prefs.edit().putInt(KEY_SPEAKER_SW_VOL_STEP, step.coerceIn(0, 15)).apply()
    }

    fun setAudioQuality(quality: AudioQuality) {
        prefs.edit().putString(KEY_QUALITY, quality.name).apply()
        _audioQuality.value = quality
    }

    fun setBtGain(level: BtGainLevel) {
        prefs.edit().putString(KEY_BT_GAIN, level.name).apply()
        _btGain.value = level
    }

    fun setPhoneGain(level: BtGainLevel) {
        prefs.edit().putString(KEY_PHONE_GAIN, level.name).apply()
        _phoneGain.value = level
    }

    fun setVoiceEnhance(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_ENHANCE, enabled).apply()
        _voiceEnhance.value = enabled
    }

    fun setAppLanguage(lang: AppLanguage) {
        // 使用 commit 确保 recreate() 立即读取到新语言
        prefs.edit().putString(KEY_LANGUAGE, lang.name).commit()
        _appLanguage.value = lang
    }

    fun setThemeMode(mode: AppThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.name).apply()
        _themeMode.value = mode
    }

    fun setOrientation(mode: AppOrientation) {
        prefs.edit().putString(KEY_ORIENTATION, mode.name).apply()
        _orientation.value = mode
    }

    fun setInterruptAlertSound(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INTERRUPT_SOUND, enabled).apply()
        _interruptAlertSound.value = enabled
    }

    fun setInterruptAlertFlash(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INTERRUPT_FLASH, enabled).apply()
        _interruptAlertFlash.value = enabled
    }

    fun setLastLanTarget(target: String) {
        prefs.edit().putString(KEY_LAST_LAN_TARGET, target.trim()).apply()
        _lastLanTarget.value = target.trim()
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

    fun recordMergeTitle(title: String) {
        val clean = title.trim()
        prefs.edit().putString(KEY_LAST_MERGE_TITLE, clean).apply()
        _lastMergeTitle.value = clean
        if (clean.isNotEmpty()) {
            val next = buildList {
                add(clean)
                _recentMergeTitles.value.forEach { if (it != clean && size < 8) add(it) }
            }
            prefs.edit().putString(KEY_RECENT_MERGE_TITLES, next.joinToString("\n")).apply()
            _recentMergeTitles.value = next
        }
    }

    fun removeRecentMergeTitle(title: String) {
        val next = _recentMergeTitles.value.filter { it != title }
        prefs.edit().putString(KEY_RECENT_MERGE_TITLES, next.joinToString("\n")).apply()
        _recentMergeTitles.value = next
    }

    fun setLastMergedPath(path: String?) {
        prefs.edit().apply {
            if (path == null) remove(KEY_LAST_MERGED_PATH) else putString(KEY_LAST_MERGED_PATH, path)
        }.apply()
        _lastMergedPath.value = path
    }

    fun setPreferredBtKey(key: String?) {
        prefs.edit().apply {
            if (key == null) remove(KEY_PREFERRED_BT_KEY) else putString(KEY_PREFERRED_BT_KEY, key)
        }.apply()
        _preferredBtKey.value = key
    }

    fun replacePath(oldPath: String, newPath: String?) {
        if (_fixedIntroPath.value == oldPath) setFixedIntro(newPath)
        if (_fixedOutroPath.value == oldPath) setFixedOutro(newPath)
        if (_lastMergedPath.value == oldPath) setLastMergedPath(newPath)
    }

    private fun readFormat(): SaveFormat = SaveFormat.M4A

    private fun readMicSource(): MicSource =
        runCatching { MicSource.valueOf(prefs.getString(KEY_MIC_SOURCE, MicSource.BLUETOOTH.name)!!) }
            .getOrDefault(MicSource.BLUETOOTH)

    private fun readPlaybackOutput(): PlaybackOutput =
        runCatching { PlaybackOutput.valueOf(prefs.getString(KEY_PLAYBACK_OUTPUT, PlaybackOutput.SPEAKER.name)!!) }
            .getOrDefault(PlaybackOutput.SPEAKER)

    private fun readAudioQuality(): AudioQuality =
        runCatching { AudioQuality.valueOf(prefs.getString(KEY_QUALITY, AudioQuality.MONO.name)!!) }
            .getOrDefault(AudioQuality.MONO)

    private fun readLanguage(): AppLanguage =
        runCatching { AppLanguage.valueOf(prefs.getString(KEY_LANGUAGE, AppLanguage.SYSTEM.name)!!) }
            .getOrDefault(AppLanguage.SYSTEM)

    private fun readBtGain(): BtGainLevel =
        runCatching { BtGainLevel.valueOf(prefs.getString(KEY_BT_GAIN, BtGainLevel.NORMAL.name)!!) }
            .getOrDefault(BtGainLevel.NORMAL)

    private fun readPhoneGain(): BtGainLevel =
        runCatching { BtGainLevel.valueOf(prefs.getString(KEY_PHONE_GAIN, BtGainLevel.NORMAL.name)!!) }
            .getOrDefault(BtGainLevel.NORMAL)

    private fun readThemeMode(): AppThemeMode =
        runCatching { AppThemeMode.valueOf(prefs.getString(KEY_THEME_MODE, AppThemeMode.SYSTEM.name)!!) }
            .getOrDefault(AppThemeMode.SYSTEM)

    private fun readOrientation(): AppOrientation =
        runCatching { AppOrientation.valueOf(prefs.getString(KEY_ORIENTATION, AppOrientation.AUTO.name)!!) }
            .getOrDefault(AppOrientation.AUTO)

    private fun readRecentTitles(): List<String> =
        prefs.getString(KEY_RECENT_MERGE_TITLES, null)
            ?.split("\n")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            ?.take(8)
            .orEmpty()

    companion object {
        private const val KEY_FORMAT = "save_format"
        private const val KEY_MIC_SOURCE = "mic_source"
        private const val KEY_PLAYBACK_OUTPUT = "playback_output"
        private const val KEY_SPEAKER_SW_VOL_STEP = "speaker_sw_vol_step"
        private const val KEY_QUALITY = "audio_quality"
        private const val KEY_BT_GAIN = "bt_mic_gain"
        private const val KEY_PHONE_GAIN = "phone_mic_gain"
        private const val KEY_VOICE_ENHANCE = "voice_enhance_denoise"
        private const val KEY_LANGUAGE = "app_language"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_ORIENTATION = "screen_orientation"
        private const val KEY_INTRO_PATH = "fixed_intro_path"
        private const val KEY_OUTRO_PATH = "fixed_outro_path"
        private const val KEY_USE_INTRO = "use_fixed_intro"
        private const val KEY_USE_OUTRO = "use_fixed_outro"
        private const val KEY_LAST_CHAPTER = "last_chapter"
        private const val KEY_LAST_MERGE_TITLE = "last_merge_title"
        private const val KEY_RECENT_MERGE_TITLES = "recent_merge_titles"
        private const val KEY_LAST_MERGED_PATH = "last_merged_path"
        private const val KEY_PREFERRED_BT_KEY = "preferred_bt_key"
        private const val KEY_INTERRUPT_SOUND = "interrupt_alert_sound"
        private const val KEY_INTERRUPT_FLASH = "interrupt_alert_flash"
        private const val KEY_LAST_LAN_TARGET = "last_lan_target"

        /** 服务等非 UI 场景直接读取当前值。 */
        fun currentFormat(context: Context): SaveFormat = AppSettings(context).saveFormat.value
        fun currentQuality(context: Context): AudioQuality = AppSettings(context).audioQuality.value
        fun currentBtGain(context: Context): BtGainLevel = AppSettings(context).btGain.value
        fun currentPhoneGain(context: Context): BtGainLevel = AppSettings(context).phoneGain.value
        fun currentVoiceEnhance(context: Context): Boolean = AppSettings(context).voiceEnhance.value
        fun currentLanguage(context: Context): AppLanguage = AppSettings(context).appLanguage.value
        fun currentOrientation(context: Context): AppOrientation = AppSettings(context).orientation.value
        fun interruptAlertSound(context: Context): Boolean = AppSettings(context).interruptAlertSound.value
        fun interruptAlertFlash(context: Context): Boolean = AppSettings(context).interruptAlertFlash.value
    }
}
