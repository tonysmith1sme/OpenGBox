package com.tony.opengbox.core.engine.client

import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import com.tony.opengbox.core.engine.model.DeviceProfile
import com.tony.opengbox.core.engine.reflect.HiddenApi
import android.os.LocaleList
import com.tony.opengbox.core.storage.GuestLocaleStore

/**
 * 设备环境注入（M3 的 Java 层部分）。
 *
 * 能注入的：
 * - Locale / 时区 → guest Resources 的 Configuration（影响日期、数字、右到左布局、Play 地区判断的一部分）；
 * - **机型字段** → `Build.BRAND / MANUFACTURER / MODEL / DEVICE / PRODUCT / HARDWARE`。
 *
 * 机型字段为什么能改：它们虽然是 `static final String`，但在 ART 上可以用 `Unsafe`
 * 直接写静态字段（[HiddenApi.setStaticObject] 走的就是这条路）。改的是**本进程**的
 * `Build` 类，所以：
 * - 只影响装了 guest 的 `:gN` 进程，宿主自己的界面（主进程）不受影响；
 * - 一进程只跑一个 guest，不存在两个应用看到不同型号的串台。
 *
 * 不注入 `Build.VERSION.SDK_INT / RELEASE`：改运行期的 SDK 版本会让框架里的
 * 版本分支错乱（该走 33 的走 29），收益远小于风险。
 */
object DeviceEnvInjector {

    data class BuildResult(
        val applied: List<String>,
        val note: String,
    )

    fun applyLocale(resources: Resources, tags: String): Boolean {
        if (tags.isBlank()) return false
        return runCatching {
            val locales = LocaleList.forLanguageTags(GuestLocaleStore.normalize(tags))
            if (locales.isEmpty) return false
            if (resources.configuration.locales == locales) return true
            val cfg = Configuration(resources.configuration)
            cfg.setLocales(locales)
            @Suppress("DEPRECATION")
            resources.updateConfiguration(cfg, resources.displayMetrics)
            true
        }.getOrDefault(false)
    }

    /**
     * 把模板里的机型字段写进本进程的 `Build`。
     *
     * @return 成功写入的字段名（诊断用；空表示模板是"跟随本机"或写入失败）
     */
    fun applyBuild(profile: DeviceProfile): BuildResult {
        if (profile.model.isBlank() && profile.brand.isBlank()) {
            return BuildResult(emptyList(), "模板为空（跟随本机），未改写 Build")
        }

        val fields = LinkedHashMap<String, String>()
        profile.brand.takeIf { it.isNotBlank() }?.let { fields["BRAND"] = it }
        profile.manufacturer.takeIf { it.isNotBlank() }?.let { fields["MANUFACTURER"] = it }
        profile.model.takeIf { it.isNotBlank() }?.let { fields["MODEL"] = it }
        profile.device.takeIf { it.isNotBlank() }?.let { fields["DEVICE"] = it }
        fields["PRODUCT"] = fields.getOrPut("PRODUCT") { fields["DEVICE"] ?: profile.device }
        fields["HARDWARE"] = fields.getOrPut("HARDWARE") { fields["DEVICE"] ?: profile.device }

        val applied = ArrayList<String>()
        for ((name, value) in fields) {
            val ok = runCatching {
                HiddenApi.setStaticObject(Build::class.java, name, value)
            }.getOrDefault(false)
            if (ok) applied += "$name=$value"
        }
        val note = when {
            applied.isEmpty() -> "Build.* 写入失败（Unsafe 不可用），guest 仍看到宿主机型"
            applied.size < fields.size -> "部分字段写入成功：${applied.joinToString(",")}"
            else -> "已注入 ${applied.size} 个机型字段"
        }
        return BuildResult(applied, note)
    }
}
