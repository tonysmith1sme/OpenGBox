package com.tony.opengbox.core.preset

import android.content.Context
import com.tony.opengbox.core.storage.AppRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 内置组件"首装即就绪"。
 *
 * 目标（与 GBox 的行为一致）：**装完 OpenGBox、第一次打开，容器里就已经有 microG**，
 * 用户不需要去任何页面点"安装"。
 *
 * 做法：应用启动时调 [ensureInstalled]：
 * - 逐个比对"内置清单里的 versionCode"与"容器登记里的 versionCode"；
 * - 只装缺失或较旧的（[ProvisionPlan] 纯逻辑、可单测）；
 * - 全部满足时只读一次登记表，代价可以忽略（不是每次都解 95 MB）。
 *
 * 版本标记存在 `opengbox_presets`，用于"内置包换了版本"时触发一次补装；
 * 但**是否真的需要装以登记表为准**——用户手动删掉 microG 后下次启动会自动补回来。
 */
object ProvisionPlan {

    /**
     * @param installed 容器登记里的 `包名 → versionCode`
     * @return 需要安装的内置包，必需项排在前面
     */
    fun plan(bundled: List<BundledPreset>, installed: Map<String, Long>): List<BundledPreset> =
        bundled
            // Bundled presets bootstrap missing packages. A manually imported
            // implementation may share its package name (Play Store vs microG
            // Companion); their version codes must never be compared as updates.
            .filter { it.packageName !in installed }
            .sortedByDescending { it.required }
}

class PresetProvisioner(
    private val context: Context,
    private val presets: PresetManager,
    private val registry: AppRegistry,
) {

    data class Summary(
        val tag: String?,
        val installed: List<String> = emptyList(),
        val skipped: List<String> = emptyList(),
        val failed: List<Pair<String, String>> = emptyList(),
    ) {
        val changed: Boolean get() = installed.isNotEmpty()
        val hasRequiredFailure: Boolean
            get() = failed.any { (name, _) -> name.isNotEmpty() }
    }

    private val prefs = context.getSharedPreferences("opengbox_presets", Context.MODE_PRIVATE)

    /** 快速判断：内置版本是否都已装进容器（只读登记表，不解包）。 */
    fun isUpToDate(): Boolean {
        val bundled = presets.bundledPresets()
        if (bundled.isEmpty()) return true
        val installed = installedVersions(bundled)
        return ProvisionPlan.plan(bundled, installed).isEmpty()
    }

    /**
     * 确保内置组件已装进容器。
     *
     * @param onProgress (阶段文字, 0..100)
     */
    suspend fun ensureInstalled(
        onProgress: (String, Int) -> Unit = { _, _ -> },
    ): Summary = withContext(Dispatchers.IO) {
        val bundled = presets.bundledPresets()
        val tag = presets.bundledReleaseTag()
        if (bundled.isEmpty()) {
            return@withContext Summary(tag = null)
        }

        val installed = installedVersions(bundled)
        val todo = ProvisionPlan.plan(bundled, installed)
        val skipped = bundled.filter { it !in todo }.map { it.displayName }

        if (todo.isEmpty()) {
            prefs.edit().putString(KEY_PROVISIONED_TAG, tag).apply()
            onProgress("内置组件已就绪", 100)
            return@withContext Summary(tag = tag, skipped = skipped)
        }

        val done = ArrayList<String>(todo.size)
        val failed = ArrayList<Pair<String, String>>(1)
        todo.forEachIndexed { index, preset ->
            onProgress("准备 ${preset.displayName}", (index * 100) / todo.size)
            val result = presets.installBundled(preset) { progress ->
                val overall = ((index * 100) + progress.percent) / todo.size
                onProgress(progress.stage, overall)
            }
            result.onSuccess {
                done += it
                markProvisioned(preset.packageName)
            }
                .onFailure { failed += preset.displayName to (it.message ?: it.javaClass.simpleName) }
        }

        // 只有全部成功才记录"已按此内置版本准备过"
        if (failed.isEmpty()) {
            prefs.edit().putString(KEY_PROVISIONED_TAG, tag).apply()
        }
        onProgress(if (failed.isEmpty()) "内置组件已就绪" else "部分内置组件安装失败", 100)
        Summary(tag = tag, installed = done, skipped = skipped, failed = failed)
    }

    /** 最近一次成功准备对应的内置版本标签。 */
    fun provisionedTag(): String? = prefs.getString(KEY_PROVISIONED_TAG, null)

    /**
     * 由**内置资产**装进容器的包名集合（不是"预设目录全集"）。
     *
     * 首页拿它来决定"标成内置组件"，而不是拿来过滤列表 —— 之前直接按
     * `PresetCatalog.ALL` 过滤，导致用户自己导入的 Play Store（`com.android.vending`）
     * 明明装成功了却在列表里看不见。
     */
    fun provisionedPackages(): Set<String> =
        prefs.getStringSet(KEY_PROVISIONED_PACKAGES, emptySet())?.toSet() ?: emptySet()

    private fun markProvisioned(packageName: String) {
        val marks = provisionedPackages().toMutableSet().apply { add(packageName) }
        prefs.edit().putStringSet(KEY_PROVISIONED_PACKAGES, marks).apply()
    }

    private fun installedVersions(bundled: List<BundledPreset>): Map<String, Long> =
        bundled.mapNotNull { preset ->
            registry.find(preset.packageName)?.let { preset.packageName to it.versionCode }
        }.toMap()

    companion object {
        private const val KEY_PROVISIONED_TAG = "provisioned_tag"
        private const val KEY_PROVISIONED_PACKAGES = "provisioned_packages"
    }
}
