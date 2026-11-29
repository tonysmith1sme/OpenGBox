package com.tony.opengbox.core.storage

import android.content.Context
import android.content.SharedPreferences

/** 轻量设置（当前只有主题模式与默认容器用户）。 */
class AppSettings(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences("opengbox_settings", Context.MODE_PRIVATE)

    var themeMode: ThemeMode
        get() = ThemeMode.entries.getOrElse(sp.getInt(KEY_THEME, ThemeMode.SYSTEM.ordinal)) { ThemeMode.SYSTEM }
        set(value) = sp.edit().putInt(KEY_THEME, value.ordinal).apply()

    var currentUserId: Int
        get() = sp.getInt(KEY_USER, ContainerPaths.DEFAULT_USER_ID)
        set(value) = sp.edit().putInt(KEY_USER, value).apply()

    var acceptedTerms: Boolean
        get() = sp.getBoolean(KEY_TERMS, false)
        set(value) = sp.edit().putBoolean(KEY_TERMS, value).apply()

    enum class ThemeMode { SYSTEM, LIGHT, DARK }

    private companion object {
        const val KEY_THEME = "theme_mode"
        const val KEY_USER = "current_user"
        const val KEY_TERMS = "accepted_terms"
    }
}
