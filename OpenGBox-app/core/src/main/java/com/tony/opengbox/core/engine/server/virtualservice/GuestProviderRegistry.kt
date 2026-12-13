package com.tony.opengbox.core.engine.server.virtualservice

import android.content.ContentProvider
import android.content.pm.ProviderInfo
import java.lang.reflect.Field

/**
 * 容器内 ContentProvider 注册表（同进程）。
 *
 * 为什么必须有这一层：`ContentResolver.query()` 的路径是
 *
 * ```
 * ContentResolver → ActivityThread.acquireProvider(name)
 *                 → IActivityManager.getContentProvider(appThread, name, userId, flags)
 * ```
 *
 * 系统里没有安装 guest 包，AMS 只会回答
 * `Failed to find provider info for <authority>` 并返回 null，
 * guest 于是拿到 `null` cursor（microG 的 `SettingsContract` 直接抛
 * `IllegalArgumentException`，页面崩溃）。
 *
 * 所以必须在 AMS 代理里拦 `getContentProvider`（见 `AmHook`），
 * 而 `ActivityThread.installProvider` 只能填本进程的 `mProviderMap`，解决不了首次解析。
 *
 * **按需创建**：guest 的 provider 之间存在依赖 —— microG 的 `ProfileProvider.onCreate`
 * 会去 `SettingsContract` 查 `com.google.android.gms.microg.settings`，而那个 provider
 * 在 manifest 里排在它后面。预先按顺序创建就会查到"还没建"的 provider，
 * 拿到 null cursor 后直接抛异常。这里改成注册"创建工厂"，谁被问到就现建谁。
 */
object GuestProviderRegistry {

    private class Entry(
        val info: ProviderInfo,
        val authorities: List<String>,
        val factory: () -> ContentProvider,
    )

    private val entries = HashMap<String, Entry>()

    /** 已创建的实例（按 authority 索引）。 */
    private val instances = HashMap<String, ContentProvider>()

    /** 创建中的 authority，防止 provider 互相查询导致无限递归。 */
    private val creating = ThreadLocal.withInitial { HashSet<Entry>() }

    @Synchronized
    fun register(info: ProviderInfo, factory: () -> ContentProvider) {
        val authority = info.authority ?: return
        val aliases = authority.split(';').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val entry = Entry(copyInfo(info), aliases, factory)
        aliases.forEach { a ->
            entries[a] = entry
            instances.remove(a)
        }
    }

    /** 已创建的实例（没有就返回 null，不会触发创建）。 */
    fun instanceFor(authority: String): ContentProvider? = synchronized(this) { instances[authority] }

    /** 已登记（可能还没实例化）的 authority 的 ProviderInfo —— 给包管理视图用。 */
    @Synchronized
    fun infoOf(authority: String): ProviderInfo? = entries[authority]?.info?.let(::copyInfo)

    private fun copyInfo(info: ProviderInfo): ProviderInfo = ProviderInfo(info).apply {
        applicationInfo = info.applicationInfo?.let { android.content.pm.ApplicationInfo(it) }
        metaData = info.metaData?.let { android.os.Bundle(it) }
    }

    @Synchronized
    fun authorities(): List<String> = entries.keys.sorted()

    @Synchronized
    fun instanceCount(): Int = instances.size

    /** 预热创建：失败只记录，不影响后续按需创建。 */
    fun warmUp(authority: String): Result<ContentProvider> = runCatching { obtain(authority) }

    private fun obtain(authority: String): ContentProvider {
        val entry = synchronized(this) {
            instances[authority]?.let { return it }
            entries[authority] ?: error("未注册的 authority：$authority")
        }
        val guard = creating.get()!!
        if (!guard.add(entry)) error("循环依赖：$authority 所属 Provider 正在创建")
        try {
            val provider = entry.factory()
            return synchronized(this) {
                check(entries[authority] === entry) { "Provider registration changed during creation: $authority" }
                val selected = instances[authority] ?: provider
                entry.authorities.forEach { a ->
                    if (entries[a] === entry) instances[a] = selected
                }
                selected
            }
        } finally {
            guard.remove(entry)
        }
    }
    /**
     * 为某个 authority 构造 `ContentProviderHolder`。
     *
     * 返回 `null` 表示不接管（交给系统）；调用方把它直接作为
     * `IActivityManager.getContentProvider` 的返回值。
     */
    fun holderFor(authority: String): Any? {
        val entry = synchronized(this) { entries[authority] } ?: return null
        return runCatching {
            val provider = obtain(authority)
            synchronized(this) {
                check(entries[authority] === entry && instances[authority] === provider) {
                    "Provider registration changed before holder creation: $authority"
                }
            }
            val getIcp = ContentProvider::class.java.getDeclaredMethod("getIContentProvider")
            getIcp.isAccessible = true
            val icp = getIcp.invoke(provider) ?: return null

            val holderCls = Class.forName("android.app.ContentProviderHolder")
            val holder = holderCls
                .getDeclaredConstructor(ProviderInfo::class.java)
                .newInstance(copyInfo(entry.info))
            holderCls.getDeclaredField("provider")
                .let { f: Field ->
                    f.isAccessible = true
                    f.set(holder, icp)
                }
            holderCls.getDeclaredField("noReleaseNeeded")
                .let { f: Field ->
                    f.isAccessible = true
                    f.setBoolean(holder, true)
                }
            holder
        }.getOrNull()
    }

    @Synchronized
    fun clear() {
        entries.clear()
        instances.clear()
    }
}
