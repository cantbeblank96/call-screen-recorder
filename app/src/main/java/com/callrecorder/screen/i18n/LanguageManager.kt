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
            LANG_ZH_CN -> LANG_ZH_CN
            LANG_ZH_TW -> LANG_ZH_TW
            LANG_EN -> LANG_EN
            else -> {
                // Follow device OS locale naturally when the user has not explicitly overridden it
                val sys = java.util.Locale.getDefault()
                when {
                    sys.language.equals("en", ignoreCase = true) -> LANG_EN
                    sys.language.equals("zh", ignoreCase = true) &&
                        (sys.country.equals("TW", ignoreCase = true) ||
                            sys.country.equals("HK", ignoreCase = true) ||
                            sys.script.equals("Hant", ignoreCase = true)) -> LANG_ZH_TW
                    else -> LANG_ZH_CN
                }
            }
        }
    }

    fun applySavedLanguage(context: Context) {
        val explicit = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_LANG, null)
            ?.trim()
        if (explicit.isNullOrEmpty()) return // Respect OS system locale without overriding
        val currentTags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        if (!currentTags.equals(explicit, ignoreCase = true)) {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(explicit))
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
