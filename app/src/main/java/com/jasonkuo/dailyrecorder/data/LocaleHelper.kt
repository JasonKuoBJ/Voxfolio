package com.jasonkuo.dailyrecorder.data

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale

/**
 * 支持应用内中英文切换（跟随系统 / 简体中文 / English），兼容 Android 8.0+。
 */
object LocaleHelper {

    fun systemLocale(): Locale = Resources.getSystem().configuration.locales[0]

    fun targetLocale(lang: AppLanguage): Locale = when (lang) {
        AppLanguage.SYSTEM -> systemLocale()
        AppLanguage.ZH -> Locale.SIMPLIFIED_CHINESE
        AppLanguage.EN -> Locale.ENGLISH
    }

    fun wrapContext(base: Context): Context {
        val lang = AppSettings.currentLanguage(base)
        val locale = targetLocale(lang)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }
}
