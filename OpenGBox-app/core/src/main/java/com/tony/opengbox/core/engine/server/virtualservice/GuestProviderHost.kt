package com.tony.opengbox.core.engine.server.virtualservice

import android.content.ContentProvider
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File
import com.tony.opengbox.core.engine.client.*
import com.tony.opengbox.core.engine.proxy.*
import com.tony.opengbox.core.engine.client.*

/**
 * guest 的 ContentProvider 初始化（GBox 组件模型里"Provider 代理"的最小等价物）。
 *
 * 现实约束：真正的 Provider 由系统在应用启动时实例化（AMS `installContentProviders`），
 * 容器没有 AMS，所以系统永远不会替 guest 建 Provider。后果是：
 * **依赖 `ContentProvider.onCreate` 做初始化的 SDK（androidx Startup、Firebase、各类
 * 启动库）在容器里等于没初始化** —— 表现为"库存在但不工作"，很难查。
 *
 * 做法：在 guest `Application.onCreate` **之前**（与真实顺序一致），
 * 扫描 APK 里声明的 Provider，逐个 `instantiate → attachInfo → onCreate`。
 *
 * 已知边界：
 * - 只做**同进程初始化**；跨进程 `query()` 仍需 ContentResolver Hook（见 docs/19 §7）；
 * - `attachInfo` 会做权限校验，失败的应用 Provider 会被跳过并记日志。
 */
class GuestProviderHost(
    private val hostContext: Context,
    private val log: (String) -> Unit = {},
) {

    data class Result(val created: List<String>, val failed: List<Pair<String, String>>)

    fun install(
        app: InstalledApp,
        loader: ClassLoader,
        context: Context,
        fillApplicationInfo: (android.content.pm.ApplicationInfo) -> Unit = {},
    ): Result {
        val providers = archiveProviders(app)
        if (providers.isEmpty()) return Result(emptyList(), emptyList())

        val created = ArrayList<String>(providers.size)
        val failed = ArrayList<Pair<String, String>>(0)

        // 只跳过"明确属于**另一个**容器应用"的 authority。
        // 真机教训：authority 与包名未必同前缀（microG 的 SettingsProvider 是
        // org.microg.gms.settings，而宿主包是 com.google.android.gms），
        // 早先按前缀推断会把 guest 自己的 provider 判成 SYSTEM 全部跳过。
        val otherGuestPackages = runCatching {
            com.tony.opengbox.core.ContainerEngine.get(context)
                .registry.list().map { it.packageName }.toSet() - app.packageName
        }.getOrDefault(emptySet())
        providers.forEach { info ->
            val className = info.name ?: return@forEach
            val owner = info.authority?.let {
                com.tony.opengbox.core.engine.server.proxy.ServerProxyConfig.ownerPackage(it)
            }
            if (owner != null && owner != app.packageName && owner in otherGuestPackages) {
                failed += className to "authority 属于其它容器应用（$owner）"
                return@forEach
            }
            runCatching {
                info.applicationInfo?.let { fillApplicationInfo(it) }
                info.packageName = app.packageName

                val clazz = loader.loadClass(className)
                if (!ContentProvider::class.java.isAssignableFrom(clazz)) {
                    error("不是 ContentProvider")
                }
                val provider = clazz.getDeclaredConstructor().newInstance() as ContentProvider
                provider.attachInfo(context, info)
                val ok = provider.onCreate()
                if (!ok) error("onCreate 返回 false")
                created += className
            }.onFailure {
                failed += className to "${it.javaClass.simpleName}: ${it.message}"
            }
        }

        log("provider 初始化：成功 ${created.size} / 失败 ${failed.size}")
        failed.forEach { (name, reason) -> log("provider 跳过 $name：$reason") }
        return Result(created, failed)
    }

    private fun archiveProviders(app: InstalledApp): List<ProviderInfo> = runCatching {
        val pm = hostContext.packageManager
        val pi = pm.getPackageArchiveInfo(
            app.apkPath,
            PackageManager.GET_PROVIDERS,
        ) ?: return emptyList()
        pi.applicationInfo?.apply {
            sourceDir = app.apkPath
            publicSourceDir = app.apkPath
        }
        pi.providers?.toList().orEmpty()
    }.getOrElse {
        log("读取 APK Provider 失败：${it.javaClass.simpleName}")
        emptyList()
    }

    @Suppress("unused")
    private fun apkOf(app: InstalledApp): File = File(app.apkPath)
}
