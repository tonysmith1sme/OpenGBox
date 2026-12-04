#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R32：让 guest 的 Window 绑定宿主 WindowManager，由系统创建真实 ViewRootImpl。

真机结论：decor 尺寸/可见性都正确但屏幕全黑 —— guest 的 View 树绑在它自己那个
不可见的 Window 上，永远不会被遍历绘制。VirtualApp/GBox 的做法是：
  1. 反射 Window.setWindowManager(宿主 wm, 宿主 windowToken, 宿主包名)
  2. 用宿主 wm.addView(guestDecor, params) 让系统给 guest 建**真实 ViewRootImpl**
  3. 失败时才回退到 container.addView（当前行为）
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

# 定位到 addView 之前的 removeView 行，替换整个"加入容器"的落点
OLD_HEAD = '''            (decor.parent as? ViewGroup)?.removeView(decor)
            container.addView(
                decor,
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )'''

NEW_HEAD = '''            (decor.parent as? ViewGroup)?.removeView(decor)

            // 首选：让 guest Window 使用宿主的 WindowManager，由系统为它创建真实
            // ViewRootImpl（否则 View 树不会被遍历绘制 —— 真机表现就是全黑）。
            var addedByWindowManager = false
            runCatching {
                val hostToken = host.window?.decorView?.windowToken
                val wm = host.windowManager
                val setWindowManager = android.view.Window::class.java.getDeclaredMethod(
                    "setWindowManager",
                    android.view.WindowManager::class.java,
                    android.os.IBinder::class.java,
                    String::class.java,
                )
                setWindowManager.isAccessible = true
                setWindowManager.invoke(activity.window, wm, hostToken, host.packageName)

                val params = activity.window?.attributes ?: android.view.WindowManager.LayoutParams()
                params.type = android.view.WindowManager.LayoutParams.TYPE_BASE_APPLICATION
                params.token = hostToken
                params.width = ViewGroup.LayoutParams.MATCH_PARENT
                params.height = ViewGroup.LayoutParams.MATCH_PARENT
                wm.addView(decor, params)
                addedByWindowManager = true
                steps += "guest window 已挂到宿主 WindowManager（真实 ViewRootImpl）"
            }.onFailure {
                steps += "WindowManager 路径失败，回退 container.addView: " + it.javaClass.simpleName
            }

            if (!addedByWindowManager) {
                container.addView(
                    decor,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }'''


def main():
    s = open(P, encoding="utf-8").read()
    if "addedByWindowManager" in s:
        print("already patched")
        return
    if OLD_HEAD not in s:
        print("anchor missing")
        return
    s = s.replace(OLD_HEAD, NEW_HEAD, 1)
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("guest window -> host WindowManager path added")


if __name__ == "__main__":
    main()
