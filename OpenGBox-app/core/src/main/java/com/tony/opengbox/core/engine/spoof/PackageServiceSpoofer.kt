package com.tony.opengbox.core.engine.spoof

import android.content.Context
import android.content.pm.ProviderInfo
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.client.GuestAppRuntime
import com.tony.opengbox.core.engine.gms.compat.GoogleProviderScope
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import com.tony.opengbox.core.engine.server.virtualservice.ContainerProviderIndex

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
 * Guest Google services and the system can declare identical provider names.
 * Resolve those through the caller's guest package view first.
 */
class PackageServiceSpoofer(
    private val context: Context,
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
        if (method != "resolveContentProvider" || returnType != ProviderInfo::class.java) return null
        val authority = args?.filterIsInstance<String>()?.firstOrNull() ?: return null
        val caller = GuestAppRuntime.processApp
        if (caller != null && authority in GoogleProviderScope.authorities) {
            val engine = ContainerEngine.get(context)
            val state = engine.gmsPackageState().forCaller(caller)
            if (GoogleProviderScope.isGuestOnly(authority, state)) {
                val pm = GuestPackageManager(context.packageManager, state, caller.virtualUid,
                    engine.paths.componentStateDir(caller.userId, caller.instanceId))
                val flags = (args.getOrNull(1) as? Number)?.toInt() ?: 0
                return ServiceBinderSpoofer.fabricated(pm.resolveContentProvider(authority, flags))
            }
        }
        // Return the original result once, including null when neither side knows the name.
        val real = forward()
        if (real != null) return ServiceBinderSpoofer.fabricated(real)
        val info = ContainerProviderIndex.resolve(authority) ?: return ServiceBinderSpoofer.fabricated(null)
        answered++
        if (answered <= 5) log("包管理应答：$authority → ${info.packageName}/${info.name}")
        return ServiceBinderSpoofer.fabricated(info)
    }
}
