package com.tony.opengbox.core.engine.server.proxy

/**
 * 服务端代理配置（对应 GBox `com.vlite.sdk.server.proxy`，3 个类）。
 *
 * 这一层回答一个问题：**guest 的某个请求，应该由服务端的哪个入口处理？**
 * GBox 在这里放的是 `ContentProviderProxy` / `ContentProviderResourceProxy` /
 * `CameraContentProviderProxy` —— 都是"把 guest 的 Provider 请求转给容器服务端"。
 *
 * 我们把它抽象成一张**纯逻辑路由表**：
 * ```
 * guestPackage + authority  →  ServerRoute（由哪个 Host 承接、是否需要实例隔离）
 * ```
 * 这样 Provider/Service 的代理入口不必各写一套 if-else，也能单测。
 */
object ServerProxyConfig {

    /** 承接方式。 */
    enum class Route {
        /** 由 `GuestProviderHost` 承接（同进程初始化 + query 转发）。 */
        PROVIDER,

        /** 由 `GuestServiceHost` 承接（bind/start 生命周期）。 */
        SERVICE,

        /** 由 `GuestActivityHost` 承接（页面渲染）。 */
        ACTIVITY,

        /** 容器不接管，交回系统。 */
        SYSTEM,
    }

    data class Decision(
        val route: Route,
        val instanceIsolated: Boolean,
        val packageName: String,
        val detail: String,
    )

    /**
     * 权威名 → 路由。
     *
     * @param authority ContentProvider 的 authority（可空）
     * @param containerPackages 容器库里的包名集合
     * @param guestPackage 当前 guest 包名
     */
    fun decide(
        authority: String?,
        containerPackages: Set<String>,
        guestPackage: String?,
    ): Decision {
        val owner = authority?.let { ownerPackage(it) }
        if (authority != null && owner == null) {
            return Decision(Route.SYSTEM, false, guestPackage.orEmpty(), "权威名无法解析：$authority")
        }
        if (owner != null && owner !in containerPackages) {
            return Decision(Route.SYSTEM, false, owner, "权威名不属于容器：$authority")
        }
        val pkg = owner ?: guestPackage
        if (pkg == null || pkg !in containerPackages) {
            return Decision(Route.SYSTEM, false, pkg.orEmpty(), "目标不在容器内")
        }
        return Decision(
            route = Route.PROVIDER,
            instanceIsolated = true,
            packageName = pkg,
            detail = "由 GuestProviderHost 承接（按实例隔离）",
        )
    }

    /**
     * 从 authority 反推包名（与 Android 的惯例一致）：
     * `com.foo.provider` → `com.foo`；`com.foo.bar.provider` → `com.foo.bar`。
     */
    fun ownerPackage(authority: String): String? {
        if (authority.isBlank()) return null
        val idx = authority.lastIndexOf('.')
        return if (idx > 0) authority.substring(0, idx) else null
    }

    /** 一行摘要（日志/设置页）。 */
    fun summary(decision: Decision): String =
        "route=${decision.route} pkg=${decision.packageName} isolated=${decision.instanceIsolated}（${decision.detail}）"
}
