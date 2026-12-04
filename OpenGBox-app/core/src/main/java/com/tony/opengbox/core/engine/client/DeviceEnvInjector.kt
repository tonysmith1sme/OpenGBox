package com.tony.opengbox.core.engine.client

import android.content.res.Configuration
import android.content.res.Resources
import com.tony.opengbox.core.engine.model.DeviceProfile
import java.util.Locale

/**
 * 设备环境注入（M3 的 Java 层部分）。
 *
 * 目前能注入的：
 * - Locale / 时区 → guest Resources 的 Configuration（影响日期、数字、右到左布局、Play 地区判断的一部分）；
 * - 设备模板里的机型字段会存进 [DeviceProfile]，供后续 native 层覆盖 `Build.*` 与 `__system_property_get`。
 *
 * 不能只靠 Java 做的：
 * - `Build.MODEL/BRAND/...` 是 static final，运行期改不了；
 * - `__system_property_get` 是 native 调用。
 * 两者都需要 native Hook（ByteHook），见 docs/09 M3 任务 T3.1。
 */
object DeviceEnvInjector {

    fun applyLocale(resources: Resources, profile: DeviceProfile): Boolean {
        val parts = profile.locale.split("-", "_")
        if (parts.isEmpty() || parts[0].isBlank()) return false
        val locale = if (parts.size > 1) Locale(parts[0], parts[1]) else Locale(parts[0])

        return runCatching {
            val cfg = Configuration(resources.configuration)
            cfg.setLocale(locale)
            @Suppress("DEPRECATION")
            resources.updateConfiguration(cfg, resources.displayMetrics)
            true
        }.getOrDefault(false)
    }
}
