package com.tony.opengbox.core.engine.context

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager

/**
 * Toast 窗口的"静默版" WindowManager。
 *
 * 为什么需要：Android 11+ 的 Toast 由**客户端**的 `android.widget.ToastPresenter`
 * 自己往 WMS 加窗口（不是 system_server 代劳）。它在我们的进程里跑，窗口的
 * `LayoutParams.packageName` 取的是 guest 的包名（`com.android.vending` 之类），
 * 而进程 uid 是宿主的 —— WMS 的 `checkPackage(attrs.packageName, uid)`
 * 直接拒绝，`WindowManagerGlobal.addView` 把它包成
 * `RuntimeException: Adding window failed` 抛出来。
 *
 * 这个异常发生在 guest 的 `onCreate` 里，会把它后面的语句一起跳过 ——
 * 路由型 Activity（microG Play Store 的 `MainActivity` 就是"跳转 + finish"）
 * 因此永远不 finish，栈上留下一张空页盖住后面真正要显示的容器页。
 *
 * 做法：只给 `ToastPresenter` 的调用链发这张代理（见 [GuestContext.getSystemService]
 * 的栈判定），把加窗请求吞掉；其它任何取 `WINDOW_SERVICE` 的代码仍然拿到真实实例，
 * 不会影响 Dialog / PopupWindow / 输入法这些真正需要窗口的路径。
 */
internal class SilentToastWindowManager(
    private val real: WindowManager,
) : WindowManager by real {

    override fun addView(view: View?, params: ViewGroup.LayoutParams?) {
        fun text(node: View?): String = when (node) {
            is android.widget.TextView -> node.text?.toString().orEmpty()
            is ViewGroup -> (0 until node.childCount).joinToString(" ") { text(node.getChildAt(it)) }
            else -> ""
        }
        com.tony.opengbox.core.engine.logger.Logger.i("guest toast: ${text(view).take(240)}")
        // 容器内没有合法的 Toast 窗口身份，加窗必失败；直接丢弃请求即可。
        // ToastPresenter 后续用 `isAttachedToWindow()` 判断，未挂载就不会再动它。
    }

    override fun updateViewLayout(view: View?, params: ViewGroup.LayoutParams?) {
        // 同上：没有 addView 就没有对应的 update。
    }

    override fun removeView(view: View?) {
        // 没有挂上过，移除是空操作。
    }

    override fun removeViewImmediate(view: View?) {
        // 同上。
    }
}

/** 判断当前调用栈是否来自 Toast 的展示器。 */
internal fun isToastPresenterCaller(): Boolean {
    val stack = Thread.currentThread().stackTrace
    for (frame in stack) {
        val name = frame.className
        if (name.endsWith("ToastPresenter") || name.endsWith("Toast\$TN")) return true
    }
    return false
}

/** 便于上层按名字取窗口服务（避免到处写 `Context.WINDOW_SERVICE` 字面量）。 */
internal const val WINDOW_SERVICE_NAME: String = Context.WINDOW_SERVICE
