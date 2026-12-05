package com.tony.opengbox.core.engine.reflect

import android.content.Context
import android.content.ContextWrapper

/**
 * 清掉 `ContextImpl.mServiceCache` 里的系统服务实例。
 *
 * 为什么必须清：`Context.getSystemService()` 会把管理器实例缓存在 `ContextImpl` 上。
 * 容器里 guest 的 Service 是**宿主 Context 的同一条缓存**（GuestContext 只是 ContextWrapper），
 * 所以只要在装我们的服务代理**之前**有人取过 `user`/`package` 之类的管理器，缓存里就是
 * **原始 binder** —— GuestContext 再往上找也不会经过 `ServiceManager.sCache`，
 * 我们装在 sCache 上的代理形同不存在（实测：Play Store 的 `query users` 报
 * MANAGE_USERS 权限错，而我们的 user 代理一次都没被调到）。
 *
 * 清掉之后，下一次 `getSystemService` 会重新走 `ServiceManager.sCache` → 拿到我们的代理。
 */
object ServiceCacheEvictor {

    /** 上一次失败的原因（诊断用）。 */
    @Volatile
    var lastNote: String = "未尝试"
        private set

    /** @return 是否清成功 */
    fun evictAll(context: Context): Boolean = runCatching {
        val impl = findContextImpl(context)
        if (impl == null) {
            lastNote = "找不到 ContextImpl（${context.javaClass.name}）"
            return false
        }
        val field = findCacheField(impl.javaClass)
        if (field == null) {
            lastNote = "找不到服务缓存字段：${impl.javaClass.declaredFields.joinToString { it.name }}"
            return false
        }
        field.isAccessible = true
        val value = field.get(impl)
        when (value) {
            is MutableMap<*, *> -> {
                val size = value.size
                @Suppress("UNCHECKED_CAST")
                (value as MutableMap<Any?, Any?>).clear()
                lastNote = "已清 ${field.name}（Map，$size 项）"
                return true
            }

            is Array<*> -> {
                // API 34+ 的 ContextImpl.mServiceCache 是 Object[]（按服务序号索引的槽位表），
                // 全部置空即可，下次 getSystemService 会重建管理器并重新走 ServiceManager.sCache。
                val size = value.size
                java.util.Arrays.fill(value, null)
                lastNote = "已清 ${field.name}（Object[$size] 全部置空）"
                return true
            }

            else -> {
                lastNote = "字段 ${field.name} 类型不认识（${field.type.name}）"
                return false
            }
        }
    }.getOrElse {
        lastNote = "异常 ${it.javaClass.simpleName}: ${it.message}"
        false
    }

    private fun findCacheField(type: Class<*>): java.lang.reflect.Field? {
        // API 版本不同字段名可能是 mServiceCache / mServiceCacheMap
        listOf("mServiceCache", "mServiceCacheMap").forEach { name ->
            runCatching { type.getDeclaredField(name) }.getOrNull()?.let { return it }
        }
        return type.declaredFields.firstOrNull {
            it.name.contains("ServiceCache", ignoreCase = true) &&
                MutableMap::class.java.isAssignableFrom(it.type)
        }
    }

    /** 只清指定名字（`Context.USER_SERVICE` 等常量值）。 */
    fun evict(context: Context, vararg names: String): Boolean = runCatching {
        val impl = findContextImpl(context) ?: return false
        val field = impl.javaClass.getDeclaredField("mServiceCache")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val map = field.get(impl) as? MutableMap<Any?, Any?> ?: return false
        names.forEach { map.remove(it) }
        true
    }.getOrDefault(false)

    private fun findContextImpl(start: Context): Any? {
        var ctx: Context? = start
        var guard = 0
        while (ctx != null && guard++ < 16) {
            if (ctx.javaClass.name == "android.app.ContextImpl") return ctx
            ctx = (ctx as? ContextWrapper)?.baseContext
        }
        return null
    }
}
