package com.tony.opengbox.core.engine.server.virtualservice

import com.tony.opengbox.core.engine.client.GuestApkFiles
import com.tony.opengbox.core.engine.gms.compat.GoogleProviderScope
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
        componentFactory: GuestComponentFactory? = null,
        processName: String = GuestAppRuntime.requestedProcessName ?: app.packageName,
        requested: ProviderInfo? = null,
        fillApplicationInfo: (android.content.pm.ApplicationInfo) -> Unit = {},
    ): Result {
        val providers = (requested?.let { listOf(it) } ?: archiveProviders(app)).filter { info ->
            info.packageName == app.packageName && (info.processName ?: app.packageName) == processName
        }.sortedByDescending { it.initOrder }
        if (providers.isEmpty()) return Result(emptyList(), emptyList())
        // Bootstrap also shares one factory across all providers in this installation.
        val factory = componentFactory ?: GuestComponentFactory(loader, providers.first().applicationInfo)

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
        val registered = mutableListOf<ProviderInfo>()
        providers.forEach { info ->
            val className = info.name ?: return@forEach
            // attachInfo and the framework provider cache publish every alias.
            if (!GoogleProviderScope.mayDeclare(info.authority, app.packageName)) {
                failed += className to "Provider 名称与容器内 Google 服务冲突"
                return@forEach
            }
            val owner = info.authority?.let {
                com.tony.opengbox.core.engine.server.proxy.ServerProxyConfig.ownerPackage(it)
            }
            if (owner != null && owner != app.packageName && owner in otherGuestPackages) {
                failed += className to "authority 属于其它容器应用（$owner）"
                return@forEach
            }
            // 只登记"怎么建"，不立刻建：guest 的 provider 之间有依赖
            // （microG 的 ProfileProvider.onCreate 会去查 SettingsProvider，
            //  而后者在 manifest 里排在后面）。谁被查到就现建谁。
            // Finalize runtime paths before the registry snapshots metadata.
            info.applicationInfo?.let { fillApplicationInfo(it) }
            info.packageName = app.packageName
            GuestProviderRegistry.register(info) {

                val clazz = loader.loadClass(className)
                if (!ContentProvider::class.java.isAssignableFrom(clazz)) {
                    error("不是 ContentProvider")
                }
                val provider = factory.provider(loader, className)
                provider.attachInfo(context, info)
                // attachInfo invokes onCreate; never initialize the provider twice.
                // 顺手填本进程的 mProviderMap（首次解析靠 AMS 代理应答，
                // 后续同进程复用靠这张表，两条路都通才稳）
                val regError = registerWithActivityThread(provider, info, context)
                if (regError != null) log("provider $className 未入 mProviderMap（AMS 层已可应答）：$regError")
                provider
            }
            registered.add(info)
        }

        // 预热：高 initOrder 优先，同值保持清单顺序；
        // 顺序导致的依赖问题由上面的按需创建兜底。
        registered.forEach { info ->
            val className = info.name ?: return@forEach
            val authority = info.authority?.split(';')?.firstOrNull()?.trim()
            if (authority.isNullOrEmpty()) return@forEach
            GuestProviderRegistry.warmUp(authority)
                .onSuccess { created += className }
                .onFailure { failed += className to "${it.javaClass.simpleName}: ${it.message}" }
        }

        log(
            "provider 初始化：成功 ${created.size} / 失败 ${failed.size}；" +
                "可应答 authority=${GuestProviderRegistry.authorities()}；" +
                "已建实例=${GuestProviderRegistry.instanceCount()}",
        )
        probeInstallPaths()
        failed.forEach { (name, reason) -> log("provider 跳过 $name：$reason") }
        return Result(created, failed)
    }

    /**
     * 把已创建好的 guest provider 注册进 `ActivityThread.mProviderMap`。
     *
     * 走框架自己的 `installProvider(Context, ContentProviderHolder, ProviderInfo,
     * boolean noisy, boolean noReleaseNeeded, boolean stable)`：传一个已经带好
     * `IContentProvider` 的 holder，框架只做注册、不重新实例化，因此不会二次
     * `onCreate`，也不会丢我们 attach 的 guest Context。
     *
     * @return null 表示成功，否则是失败原因。
     */
    private fun registerWithActivityThread(
        provider: ContentProvider,
        info: ProviderInfo,
        context: Context,
    ): String? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        val current = at.getMethod("currentActivityThread").invoke(null)
            ?: return "currentActivityThread 为 null"

        val getIcp = ContentProvider::class.java.getDeclaredMethod("getIContentProvider")
        getIcp.isAccessible = true
        val icp = getIcp.invoke(provider) ?: return "getIContentProvider 返回 null"

        val holderCls = Class.forName("android.app.ContentProviderHolder")
        val holder = holderCls
            .getDeclaredConstructor(ProviderInfo::class.java)
            .newInstance(info)
        val providerField = holderCls.getDeclaredField("provider")
        providerField.isAccessible = true
        providerField.set(holder, icp)
        runCatching {
            val noRelease = holderCls.getDeclaredField("noReleaseNeeded")
            noRelease.isAccessible = true
            noRelease.setBoolean(holder, true)
        }

        val install = at.getDeclaredMethod(
            "installProvider",
            Context::class.java,
            holderCls,
            ProviderInfo::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        )
        install.isAccessible = true
        install.invoke(current, context, holder, info, false, true, false)
        null
    }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }

    /**
     * 探测把 guest provider 挂进 `ActivityThread` 的可用入口。
     *
     * 背景：provider 只是 `newInstance + attachInfo + onCreate` 还不足以让
     * `ContentResolver` 解析到它 —— resolver 走的是
     * `ActivityThread.acquireProvider → IActivityManager.getContentProvider`，
     * 查的是 `ActivityThread.mProviderMap`。GBox 的解法是直接调框架自己的
     * `ActivityThread.installProvider(...)`（`client/k.java:378`）。
     *
     * 这个方法在这个 API 版本上的重载个数/参数类型随版本变化，所以先打印出来，
     * 再据此实现精确调用。
     */
    private fun probeInstallPaths() {
        runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val overloads = at.declaredMethods
                .filter { it.name == "installProvider" }
                .map { m -> m.parameterTypes.joinToString(", ") { it.simpleName } }
            log("ActivityThread.installProvider 重载(" + overloads.size + "): " + overloads.joinToString(" | "))
        }.onFailure { log("installProvider 探测失败：${it.javaClass.simpleName}") }

        runCatching {
            val cp = android.content.ContentProvider::class.java
            val m = cp.declaredMethods.firstOrNull { it.name == "getIContentProvider" }
            log("ContentProvider.getIContentProvider: " + (m?.name ?: "缺失"))
        }.onFailure { log("getIContentProvider 探测失败：${it.javaClass.simpleName}") }

        runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val f = at.declaredFields.firstOrNull { it.name == "mProviderMap" }
            log("ActivityThread.mProviderMap: " + (f?.type?.name ?: "缺失"))
        }.onFailure { log("mProviderMap 探测失败：${it.javaClass.simpleName}") }
    }

    private fun archiveProviders(app: InstalledApp): List<ProviderInfo> = runCatching {
        val pm = hostContext.packageManager
        val pi = GuestApkFiles.packageInfo(pm, app,
            PackageManager.GET_PROVIDERS or PackageManager.GET_META_DATA,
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
