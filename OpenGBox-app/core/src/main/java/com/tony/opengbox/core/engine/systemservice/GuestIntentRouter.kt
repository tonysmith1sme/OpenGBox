package com.tony.opengbox.core.engine.systemservice

import com.tony.opengbox.core.engine.proxy.*

/**
 * 意图路由（纯逻辑，可 JVM 单测）。
 *
 * 多 Activity 的关键难点：guest 的 `Activity.startActivity()` 走的是
 * `Instrumentation.execStartActivity(...)`（隐藏 API，SDK 里不可覆写），最终落到
 * `IActivityTaskManager.startActivity(...)`。guest 的组件**不在宿主 manifest 里**，
 * 直接交给 AMS 只会得到 `ActivityNotFoundException`。
 *
 * 做法（GBox 的 stub 组件同理）：在 AM 代理那里把目标换成宿主真实存在的
 * `ProxyActivity`，把 guest 包名 + 目标组件塞进 extra，再由容器页把 guest Activity 跑起来。
 */
data class IntentSpec(
    val componentPackage: String?,
    val componentClass: String?,
    val action: String?,
    val callingPackage: String?,
    /** `Intent.setPackage(...)` 的值。隐式 intent（无 component）靠它定位容器内应用。 */
    val packageName: String? = null,
) {
    /** 是否指向某个容器内的应用。 */
    fun targetsAny(containerPackages: Set<String>): String? =
        componentPackage?.takeIf { it in containerPackages }
}

sealed interface IntentRoute {
    /** 交回系统（原样转发）。 */
    data object PassThrough : IntentRoute

    /** 目标在容器内 → 改写成宿主 [ProxyActivity] 的启动请求。 */
    data class Guest(val guestPackage: String, val componentClass: String?) : IntentRoute
}

object GuestIntentRouter {

    /**
     * @param containerPackages 容器库里的包名集合
     * @param hostPackage 宿主（容器）自己的包名
     */
    fun route(spec: IntentSpec, containerPackages: Set<String>, hostPackage: String): IntentRoute {
        // 1) host 自己的组件：绝不能拦（否则 ProxyActivity 会自我递归）
        if (spec.componentPackage == hostPackage) return IntentRoute.PassThrough

        // 2) 明确指向容器内应用 → 转给代理页
        spec.targetsAny(containerPackages)?.let { guest ->
            return IntentRoute.Guest(guest, spec.componentClass)
        }

        // 3) 隐式意图 + setPackage 指向容器内应用 → 同样是容器内跳转。
        //    典型：Vending 的 MainActivity 用
        //    `Intent(ACTION_MAIN).setPackage("com.google.android.gms")` 拉起 microG 设置页。
        //    这类 intent 没有 component，若直接放行给系统，会拿到
        //    ActivityNotFoundException（guest 包根本没装进系统），外层 catch 再 Toast 报错。
        //    组件留空 → 由容器回落到该应用的 launcher Activity。
        spec.packageName?.takeIf { it in containerPackages }?.let { guest ->
            return IntentRoute.Guest(guest, spec.componentClass)
        }

        // 4) 其余隐式意图：交回系统处理（浏览器/商店等）
        //    这里不猜"是哪个 guest 发的"，猜错会把外部跳转关进容器。
        return IntentRoute.PassThrough
    }
}
