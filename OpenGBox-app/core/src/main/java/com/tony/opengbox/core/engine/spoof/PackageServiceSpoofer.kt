package com.tony.opengbox.core.engine.spoof

import android.content.pm.ProviderInfo

/**
 * 容器内的 **PackageManagerService 应答**（`package` 服务 / `IPackageManager`）。
 *
 * 为什么需要：Play Store（以及 GMS 里不少库）不走 Java 层的 `PackageManager` 包装，
 * 而是直接拿 `IPackageManager`（binder）查 provider。容器里的 provider 对系统 PMS
 * 根本不存在，于是它在 `Application.onCreate` 里加载 config 时抛：
 * ```
 * SecurityException: Failed to find provider com.google.android.gsf.gservices for user 0;
 *   expected to find a valid ContentProvider for this authority
 * ```
 * 这句文案在 `services.jar` 里（我们在 dex 里搜不到），说明是**系统侧**抛回来的 ——
 * 也解释了为什么我们前面把 provider 建好、ContentResolver 自检都通，它仍然报错：
 * 它查的是 PMS，不是 ContentResolver。
 *
 * 应答规则：
 * - `resolveContentProvider` / `resolveContentProviderAsync` 之类：先让系统答，
 *   答不上再查容器里的 provider 索引（[ContainerProviderIndex]）；
 * - `queryContentProviders`：系统结果 + 容器声明合并。
 */
class PackageServiceSpoofer(
    private val log: (String) -> Unit,
) {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    private var answered = 0

    fun status(): String = when {
        installed -> "包管理应答：已接管（容器 provider 应答 $answered 次）"
        failure != null -> "包管理应答：不可用（$failure）"
        else -> "包管理应答：未初始化"
    }

    @Synchronized
    fun install(): Boolean {
        if (installed) return true
        if (failure != null) return false
        val result = ServiceBinderSpoofer.install(
            serviceName = "package",
            interfaceName = "android.content.pm.IPackageManager",
            label = "package",
            log = log,
            fabricate = ::fabricate,
        )
        installed = result.installed
        if (!result.installed) failure = result.note
        log(status())
        return installed
    }

    private fun fabricate(
        method: String,
        args: Array<Any?>?,
        returnType: Class<*>?,
        forward: () -> Any?,
    ): ServiceBinderSpoofer.Fabricated? {
        if (!method.startsWith("resolveContentProvider")) return null
        // 系统要是知道这个 provider（宿主自己的），保持原样
        val real = runCatching { forward() }.getOrNull()
        if (real != null) return null

        val authority = args?.filterIsInstance<String>()?.firstOrNull() ?: return null
        val info = com.tony.opengbox.core.engine.server.virtualservice.ContainerProviderIndex
            .resolve(authority) ?: return null
        answered++
        if (answered <= 5) log("包管理应答：$authority → ${info.packageName}/${info.name}")
        return ServiceBinderSpoofer.fabricated(info as ProviderInfo)
    }
}
