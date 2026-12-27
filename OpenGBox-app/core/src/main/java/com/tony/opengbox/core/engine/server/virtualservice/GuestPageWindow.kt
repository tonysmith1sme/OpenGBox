package com.tony.opengbox.core.engine.server.virtualservice

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.tony.opengbox.core.engine.proxy.LoginActivityProcess

/** Compose 和登录 WebView 需要真实的视图树、焦点与输入连接。 */
internal fun usesHostWindow(pkg: String, activity: String): Boolean =
    pkg == "com.android.vending" || pkg == "com.tony.opengbox.probe" ||
        LoginActivityProcess.matches(pkg, activity)

/** 直接加入代理页，系统会分发 attach、测量、按键、输入法和 detach。 */
internal fun embedGuestDecor(container: ViewGroup, decor: View, floating: Boolean) {
    val size = if (floating) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
    container.addView(decor, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
}
