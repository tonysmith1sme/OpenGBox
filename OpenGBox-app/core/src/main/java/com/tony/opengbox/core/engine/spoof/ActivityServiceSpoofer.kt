package com.tony.opengbox.core.engine.spoof

/**
 * 容器内的 **`activity` 服务准入应答**（`ServiceManager.sCache` 层）。
 *
 * 为什么单独做一层：`ActivityManager` 的单例我们已经接管（`AmHook`），但 GMS 有些库
 * 直接 `IActivityManager.Stub.asInterface(ServiceManager.getService("activity"))`
 * 拿**原始 binder**（或者缓存在自己的静态字段里），完全绕过单例代理。
 *
 * 实测证据（Play Store 40 的 AMS 调用直方图）：
 * ```
 * startService=4 getServices=4 checkPermissionForDevice=2 checkUriPermission=1 getContentProvider=1
 * ```
 * 一次 `checkContentProviderAccess` 都没有 —— 而那句
 * `SecurityException: Failed to find provider … expected to find a valid ContentProvider`
 * 正是 `services.jar` 里 `ActivityManagerService.checkContentProviderAccess` 抛的。
 * 也就是说：Play Store 是**绕过单例、直连 binder** 去问系统的，系统不认识容器里的 authority。
 *
 * 所以这里在 `ServiceManager.sCache` 这一层再拦一次：容器里的 authority 直接放行（返回
 * 空实现，让调用方继续走 ContentResolver，那条路我们能应答）。
 */
class ActivityServiceSpoofer(
    private val log: (String) -> Unit,
) {

    @Volatile
    private var failure: String? = null

    @Volatile
    private var installed = false

    private var allowed = 0

    fun status(): String = when {
        installed -> "activity 直连应答：已接管（容器 authority 放行 $allowed 次）"
        failure != null -> "activity 直连应答：不可用（$failure）"
        else -> "activity 直连应答：未初始化"
    }

    @Synchronized
    fun install(): Boolean {
        if (installed) return true
        if (failure != null) return false
        val result = ServiceBinderSpoofer.install(
            serviceName = "activity",
            interfaceName = "android.app.IActivityManager",
            label = "activity-binder",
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
        if (!method.startsWith("checkContentProviderAccess")) return null
        val authority = args?.filterIsInstance<String>()?.firstOrNull() ?: return null
        val known = com.tony.opengbox.core.engine.server.virtualservice.GuestProviderRegistry
            .authorities().contains(authority) ||
            com.tony.opengbox.core.engine.server.virtualservice.ContainerProviderIndex
                .resolve(authority) != null
        if (!known) return null
        allowed++
        if (allowed <= 5) log("activity 直连应答：checkContentProviderAccess($authority) → 放行")
        return ServiceBinderSpoofer.fabricated(null)
    }
}
