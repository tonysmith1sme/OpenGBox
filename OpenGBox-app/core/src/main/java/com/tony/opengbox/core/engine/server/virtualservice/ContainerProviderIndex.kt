package com.tony.opengbox.core.engine.server.virtualservice

import com.tony.opengbox.core.engine.client.GuestApkFiles
import android.content.Context
import android.content.pm.ProviderInfo

/**
 * 容器内 provider 的**包管理视图**：`authority → ProviderInfo`。
 *
 * 为什么需要：Play Store 的 GMS config 加载会先用 `PackageManager.resolveContentProvider`
 * 查 `com.google.android.gsf.gservices`，查不到就直接抛
 * ```
 * SecurityException: Failed to find provider … expected to find a valid ContentProvider
 * ```
 * —— 完全不走 ContentResolver，所以我们把 provider 建好也没用（实测：同一时刻
 * 我们自己的 `ContentResolver.call` 成功，它仍然报错）。
 *
 * 数据来源两级：
 * 1. `GuestProviderRegistry` 里**已创建**的 provider（最快）；
 * 2. 容器库里各应用 APK 清单声明的 provider（按需扫描并缓存）。
 */
object ContainerProviderIndex {

    private val cache = HashMap<String, ProviderInfo?>()

    @Volatile
    private var hostContext: Context? = null

    fun attach(context: Context) {
        hostContext = context
    }

    /** @return 该 authority 在容器里的 ProviderInfo；没有则 null（调用方回落到宿主 PMS）。 */
    fun resolve(authority: String?): ProviderInfo? {
        if (authority.isNullOrEmpty()) return null
        GuestProviderRegistry.infoOf(authority)?.let { return it }
        cache[authority]?.let { return it }
        if (cache.containsKey(authority)) return null

        val ctx = hostContext ?: return null
        val engine = runCatching { com.tony.opengbox.core.ContainerEngine.get(ctx) }.getOrNull()
            ?: return null
        val apps = runCatching { engine.registry.list() }.getOrDefault(emptyList())
        var found: ProviderInfo? = null
        for (app in apps) {
            val providers = runCatching {
                GuestApkFiles.packageInfo(ctx.packageManager, app,
                    android.content.pm.PackageManager.GET_PROVIDERS,
                )?.providers?.toList().orEmpty()
            }.getOrDefault(emptyList())
            val hit = providers.firstOrNull { info ->
                info.authority?.split(';')?.map { it.trim() }?.contains(authority) == true
            }
            if (hit != null) {
                hit.packageName = app.packageName
                found = hit
                break
            }
        }
        cache[authority] = found
        return found
    }

    /** 诊断用：已缓存的 authority 数。 */
    fun cachedCount(): Int = synchronized(cache) { cache.size }
}
