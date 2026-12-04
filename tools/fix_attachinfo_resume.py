#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R31d：把 AttachInfo 分发从 onCreate 延后到 onResume（宿主窗口 attach 之后）。"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")


def main():
    s = open(P, encoding="utf-8").read()

    # 1) onCreate 阶段改成"记下来，稍后分发"
    s2 = re.sub(
        r"                runCatching \{\n                    val hostDecor = host\.window\?\.decorView.*?\n                \}\.onFailure \{\n.*?\n                \}\n",
        '                // 宿主窗口此刻还没 attach（mAttachInfo 为 null），先记下来，\n'
        '                // 等 onResume（宿主已 attach）再分发 AttachInfo。\n'
        '                pendingAttachView = decor\n',
        s,
        flags=re.S,
    )
    if s2 == s:
        print("onCreate block not matched")
        return
    s = s2

    # 2) 字段
    anchor_field = "    private var nextStartId = 1" if "    private var nextStartId = 1" in s else None
    if anchor_field is None:
        # 找一个确定的字段位置
        anchor_field = "    private val registry"
    s = s.replace(
        anchor_field,
        "    /** 等待分发 AttachInfo 的 guest 视图（宿主 onResume 后处理）。 */\n"
        "    private var pendingAttachView: android.view.View? = null\n\n" + anchor_field,
        1,
    )

    # 3) resume() 里补分发
    old_resume = "    fun resume() = guard { guest?.let { invokeLifecycle(it, \"onResume\") } }"
    new_resume = '''    fun resume() {
        guard { guest?.let { invokeLifecycle(it, "onResume") } }
        pendingAttachView?.let { view ->
            pendingAttachView = null
            runCatching {
                val attachInfo = host.window?.decorView?.let {
                    com.tony.opengbox.core.engine.reflect.HiddenApi.getInstanceObject(it, "mAttachInfo")
                }
                if (attachInfo == null) {
                    steps += "dispatchAttachedToWindow: 宿主仍未 attach（mAttachInfo=null）"
                } else {
                    val dispatch = android.view.View::class.java.getDeclaredMethod(
                        "dispatchAttachedToWindow",
                        Class.forName("android.view.View\\$AttachInfo"),
                        Int::class.javaPrimitiveType,
                    )
                    dispatch.isAccessible = true
                    dispatch.invoke(view, attachInfo, 0)
                    view.requestLayout()
                    view.invalidate()
                    steps += "dispatchAttachedToWindow: ok（宿主绘制链路）"
                }
            }.onFailure {
                steps += "dispatchAttachedToWindow 失败: " + it.javaClass.simpleName + ": " + it.message
            }
        }
    }'''
    if old_resume not in s:
        print("resume anchor missing")
        return
    s = s.replace(old_resume, new_resume, 1)

    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("attachinfo dispatch moved to onResume")


if __name__ == "__main__":
    main()
