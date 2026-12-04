package com.tony.opengbox.core.engine.application

import android.content.Intent
import com.tony.opengbox.core.engine.proxy.*

/**
 * 启动类替换的**纯逻辑**部分（对应 GBox `com.vlite.sdk.application.InstrumentationProxy`
 * 里"把桩类换成 guest 类"的判断）。
 *
 * 场景：manifest 里声明的是 1200 个组件桩（R1）。当系统要启动 `ComponentProxyStubs$Activity01`
 * 时，容器需要把它换成 guest 真正的 Activity 类：
 *
 * ```
 * 桩 Activity 被 AMS 拉起
 *   → ActivityThread 调 Instrumentation.newActivity(cl, className = 桩类, intent)
 *   → 我们在这里把 className 换成 intent 里带的 guest 组件
 *   → 用 guest 的 ClassLoader 加载
 * ```
 */
object LaunchClassResolver {

    /**
     * @param stubClassName 系统要启动的类（通常是桩）
     * @param intent 启动意图（容器会带上 [EXTRA_PACKAGE] / [EXTRA_COMPONENT]）
     * @return 需要替换成的类名；null 表示不替换（按原样交给系统）
     */
    fun resolve(stubClassName: String?, intent: Intent?): String? {
        if (stubClassName.isNullOrEmpty() || intent == null) return null
        if (!isStub(stubClassName)) return null

        val target = intent.getStringExtra(EXTRA_COMPONENT)
        val pkg = intent.getStringExtra(EXTRA_PACKAGE)
        if (target.isNullOrEmpty() || pkg.isNullOrEmpty()) return null

        // EXTRA_COMPONENT 可能是 "pkg/Cls" 或 "pkg/Cls$Inner" 形式
        val cls = target.substringAfterLast('/').takeIf { it.isNotEmpty() } ?: return null
        return cls
    }

    /** @return guest 组件所属包名（替换时需要它的 ClassLoader） */
    fun guestPackage(intent: Intent?): String? =
        intent?.getStringExtra(EXTRA_PACKAGE)?.takeIf { it.isNotEmpty() }

    /** 是否是组件桩类（与 `ComponentProxyStubs` 的命名一致）。 */
    fun isStub(className: String): Boolean =
        className.contains("ComponentProxyStubs$") || className.contains("SlotProcesses$")

    const val EXTRA_PACKAGE = "opengbox.extra.package"
    const val EXTRA_COMPONENT = "opengbox.extra.component"
}
