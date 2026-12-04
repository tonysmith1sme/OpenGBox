#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R31c：给 guest decorView 分发宿主的 AttachInfo。

真机数据：decor 1152x2256、content FrameLayout 1152x2256、vis=VISIBLE —— 布局完全正确，
但屏幕全黑，说明 View 树从未被 draw（没有 attach 到真实的 ViewRootImpl）。

修法（VirtualApp/GBox 同款）：把宿主 decorView 的 `mAttachInfo` 反射取出，
再对 guest decorView 调 `dispatchAttachedToWindow(attachInfo, VISIBLE)`，
让它进入真实的绘制链路。
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

ANCHOR = "                decor.invalidate()"

ADD = '''                decor.invalidate()

                // 关键：decorView 必须挂到**宿主的 AttachInfo** 上才会真正被绘制，
                // 否则尺寸/可见性都对但屏幕全黑（真机实测）。
                runCatching {
                    val hostDecor = host.window?.decorView
                    val attachInfo = hostDecor?.let {
                        com.tony.opengbox.core.engine.reflect.HiddenApi.getInstanceObject(it, "mAttachInfo")
                    }
                    if (attachInfo == null) {
                        steps += "dispatchAttachedToWindow: 拿不到宿主 mAttachInfo"
                    } else {
                        val attachInfoClass = Class.forName("android.view.View$AttachInfo")
                        val dispatch = android.view.View::class.java.getDeclaredMethod(
                            "dispatchAttachedToWindow",
                            attachInfoClass,
                            Int::class.javaPrimitiveType,
                        )
                        dispatch.isAccessible = true
                        dispatch.invoke(decor, attachInfo, 0)
                        decor.requestLayout()
                        decor.invalidate()
                        steps += "dispatchAttachedToWindow: ok（已接入宿主绘制链路）"
                    }
                }.onFailure {
                    steps += "dispatchAttachedToWindow 失败: " + it.javaClass.simpleName + ": " + it.message
                }
'''


def main():
    s = open(P, encoding="utf-8").read()
    if "dispatchAttachedToWindow" in s:
        print("already patched")
        return
    if ANCHOR not in s:
        print("anchor missing")
        return
    s = s.replace(ANCHOR, ADD, 1)
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("dispatchAttachedToWindow added")


if __name__ == "__main__":
    main()
