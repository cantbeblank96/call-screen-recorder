package com.callrecorder.screen.i18n

import android.content.Context
import androidx.fragment.app.Fragment

/**
 * Lightweight runtime localization helper for dynamic Kotlin UI strings,
 * strictly aligned with [LanguageManager] (Simplified Chinese, Traditional Chinese, English).
 */
object L10n {
    fun isEn(context: Context): Boolean =
        LanguageManager.getSavedLanguage(context) == LanguageManager.LANG_EN

    fun isTw(context: Context): Boolean =
        LanguageManager.getSavedLanguage(context) == LanguageManager.LANG_ZH_TW

    fun t(context: Context, zhCn: String, en: String, zhTw: String? = null): String {
        return when (LanguageManager.getSavedLanguage(context)) {
            LanguageManager.LANG_EN -> en
            LanguageManager.LANG_ZH_TW -> zhTw ?: zhCn
            else -> zhCn
        }
    }
}

fun Context.tr(zhCn: String, en: String, zhTw: String? = null): String =
    L10n.t(this, zhCn, en, zhTw)

fun Fragment.tr(zhCn: String, en: String, zhTw: String? = null): String =
    L10n.t(requireContext(), zhCn, en, zhTw)
