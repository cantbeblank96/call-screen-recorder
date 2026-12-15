package com.callrecorder.screen.i18n

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/**
 * Manages in-app language switching between Simplified Chinese (default),
 * Traditional Chinese, and English using AndroidX AppCompatDelegate.
 */
object LanguageManager {

    const val LANG_ZH_CN = "zh-CN"
    const val LANG_ZH_TW = "zh-TW"
    const val LANG_EN = "en"

    private const val PREF = "call_recorder_prefs"
    private const val KEY_LANG = "app_language_tag"

    fun getSavedLanguage(context: Context): String {
        val saved = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_LANG, null)
            ?.trim()
        return when (saved) {
            LANG_ZH_TW -> LANG_ZH_TW
            LANG_EN -> LANG_EN
            else -> LANG_ZH_CN
        }
    }

    fun applySavedLanguage(context: Context) {
        val tag = getSavedLanguage(context)
        val currentTags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        if (!currentTags.equals(tag, ignoreCase = true)) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
        }
    }

    fun setLanguage(context: Context, tag: String) {
        val normalized = when (tag) {
            LANG_ZH_TW -> LANG_ZH_TW
            LANG_EN -> LANG_EN
            else -> LANG_ZH_CN
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANG, normalized)
            .apply()
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(normalized))
    }

    fun displayNameFor(tag: String): String = when (tag) {
        LANG_ZH_TW -> "繁體中文"
        LANG_EN -> "English"
        else -> "简体中文"
    }
}
