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

    /**
     * 首次使用引导是否走完。
     *
     * 只要用户点了"开始使用"或"跳过"就置 true；下载失败、中途退出都不置，
     * 下次启动还会再引导一次。
     */
    var onboardingCompleted: Boolean
        get() = sp.getBoolean(KEY_ONBOARDING, false)
        set(value) = sp.edit().putBoolean(KEY_ONBOARDING, value).apply()

    /**
     * ActivityThread 托管开关（对应 GBox 默认开启的 Instrumentation 代理）。
     *
     * 默认**关闭**：它会替换 `ActivityThread.mInstrumentation`，生命周期语义整体改变，
     * 必须真机验证 `onActivityResult`/`launchMode`/状态恢复都正常后才建议打开。
     */
    var activityThreadHosting: Boolean
        get() = sp.getBoolean(KEY_HOSTING, false)
        set(value) = sp.edit().putBoolean(KEY_HOSTING, value).apply()

    /**
     * 容器内的位置伪造（默认开）。
     *
     * 关掉就退回宿主真实定位：真实位置会泄露给容器内的应用。
     */
    var spoofLocation: Boolean
        get() = sp.getBoolean(KEY_SPOOF_LOCATION, true)
        set(value) = sp.edit().putBoolean(KEY_SPOOF_LOCATION, value).apply()

    /** 容器内的运营商 / 设备标识伪造（默认开；无 SIM 设备上关掉只剩空值）。 */
    var spoofTelephony: Boolean
        get() = sp.getBoolean(KEY_SPOOF_TELEPHONY, true)
        set(value) = sp.edit().putBoolean(KEY_SPOOF_TELEPHONY, value).apply()

    /** 容器内的 WiFi 伪造（默认开：扫描结果与已保存网络一律返回空，避免泄露真实邻居）。 */
    var spoofWifi: Boolean
        get() = sp.getBoolean(KEY_SPOOF_WIFI, true)
        set(value) = sp.edit().putBoolean(KEY_SPOOF_WIFI, value).apply()

    /** 容器内的存储容量伪造（默认开：报容器自己的配额，而不是整机剩余空间）。 */
    var spoofStorage: Boolean
        get() = sp.getBoolean(KEY_SPOOF_STORAGE, true)
        set(value) = sp.edit().putBoolean(KEY_SPOOF_STORAGE, value).apply()

    /** 网络状态隔离（抹掉 SSID、收敛网络枚举；不改在线状态）。 */
    var spoofConnectivity: Boolean
        get() = sp.getBoolean(KEY_SPOOF_CONNECTIVITY, true)
        set(value) = sp.edit().putBoolean(KEY_SPOOF_CONNECTIVITY, value).apply()

    /** 剪贴板隔离（容器内独立剪贴板，不读写宿主）。 */
    var spoofClipboard: Boolean
        get() = sp.getBoolean(KEY_SPOOF_CLIPBOARD, true)
        set(value) = sp.edit().putBoolean(KEY_SPOOF_CLIPBOARD, value).apply()

    /** 蓝牙设备清单隔离（已配对/已连接设备返回空；开关状态不伪造）。 */
    var spoofBluetooth: Boolean
        get() = sp.getBoolean(KEY_SPOOF_BLUETOOTH, true)
        set(value) = sp.edit().putBoolean(KEY_SPOOF_BLUETOOTH, value).apply()

    /** 快捷方式隔离（建快捷方式应答成功、列表返回空）。 */
    var spoofShortcut: Boolean
        get() = sp.getBoolean(KEY_SPOOF_SHORTCUT, true)
        set(value) = sp.edit().putBoolean(KEY_SPOOF_SHORTCUT, value).apply()

    /** 假坐标（纬度）。 */
    var spoofLatitude: Float
        get() = sp.getFloat(KEY_SPOOF_LAT, 39.908722f)
        set(value) = sp.edit().putFloat(KEY_SPOOF_LAT, value).apply()

    /** 假坐标（经度）。 */
    var spoofLongitude: Float
        get() = sp.getFloat(KEY_SPOOF_LON, 116.397499f)
        set(value) = sp.edit().putFloat(KEY_SPOOF_LON, value).apply()

    enum class ThemeMode { SYSTEM, LIGHT, DARK }

    private companion object {
        const val KEY_THEME = "theme_mode"
        const val KEY_USER = "current_user"
        const val KEY_TERMS = "accepted_terms"
        const val KEY_ONBOARDING = "onboarding_completed"
        const val KEY_HOSTING = "activity_thread_hosting"
        const val KEY_SPOOF_LOCATION = "spoof_location"
        const val KEY_SPOOF_TELEPHONY = "spoof_telephony"
        const val KEY_SPOOF_WIFI = "spoof_wifi"
        const val KEY_SPOOF_STORAGE = "spoof_storage"
        const val KEY_SPOOF_LAT = "spoof_latitude"
        const val KEY_SPOOF_LON = "spoof_longitude"
        const val KEY_SPOOF_CONNECTIVITY = "spoof_connectivity"
        const val KEY_SPOOF_CLIPBOARD = "spoof_clipboard"
        const val KEY_SPOOF_BLUETOOTH = "spoof_bluetooth"
        const val KEY_SPOOF_SHORTCUT = "spoof_shortcut"
    }
}
