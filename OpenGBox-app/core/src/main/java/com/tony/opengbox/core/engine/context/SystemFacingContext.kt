package com.tony.opengbox.core.engine.context

import android.content.Context
import android.content.ContextWrapper

/**
 * 面向系统的 Context 包装（R53）。
 *
 * 问题（tolerated.log 实测）：
 * ```
 * Caused by: java.lang.SecurityException: Package com.android.vending not in UID 10051
 *   at ToastPresenter.show → addToastView → WMS.addWindow → 拒绝
 * ```
 * 系统在 Toast/窗口这类调用上用 `getPackageName()` 校验"包名 ↔ UID"，
 * guest 包名不属于宿主 UID，必然失败；而 guest 内部逻辑又必须看到自己的包名。
 *
 * 折中：只把 **PackageManager 之外**的少数入口换成这个包装 ——
 * `getPackageName()`/`getOpPackageName()` 返回宿主包名（系统校验通过），
 * 其余全部委托给真正的 [GuestContext]（它的内部逻辑用 `guestPackage` 字段，不受影响）。
 *
 * 注意：这会改变 guest 代码自己调用 `getPackageName()` 时看到的值，
 * 若发现 guest 因此出错（路径/PM 查询），需要改为按调用栈区分。
 */
class SystemFacingContext(
    private val guest: GuestContext,
    private val hostPackageName: String,
) : ContextWrapper(guest) {

    override fun getPackageName(): String = hostPackageName

    override fun getOpPackageName(): String = hostPackageName
}
