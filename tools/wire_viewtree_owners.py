#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R34b：给 guest 的 decorView 补 ViewTree owners（Compose 能显示的前提）。

真机事实：View 版 guest（probe-guest）通过绘制桥已正常显示，
但 Play Store（microG Vending，Compose UI）仍空白 —— ComposeView 在 attach 时
需要沿 View 树找到 LifecycleOwner / SavedStateRegistryOwner / ViewModelStoreOwner，
找不到就不组合任何内容（静默空白）。

这里用反射调用 androidx 的 ViewTree*Owner.set(view, owner)，owner 直接借用宿主 Activity
（它本身就是这三个 owner）。core 模块不依赖 androidx.lifecycle，但同一 APK 内类存在，
反射调用即可，失败也不影响非 Compose 应用。
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

ANCHOR = "            render.guestView = decor"

ADD = '''            // Compose 前提：ViewTree owners 必须在 attach 前挂到根视图上，
            // 否则 ComposeView 不组合（表现为整屏空白）。
            runCatching {
                attachViewTreeOwners(decor)
                steps += "ViewTree owners 已挂载（Compose 可组合）"
            }.onFailure {
                steps += "ViewTree owners 挂载失败: " + it.javaClass.simpleName
            }
            render.guestView = decor'''

HELPER = '''
    /**
     * 把宿主 Activity 的三个 owner 挂到 guest 根视图上（Compose 组合所需）。
     * 全部走反射：core 不依赖 androidx.lifecycle，但 APK 内类存在。
     */
    private fun attachViewTreeOwners(root: android.view.View) {
        val attempts = listOf(
            Triple(
                "androidx.lifecycle.ViewTreeLifecycleOwner",
                "androidx.lifecycle.LifecycleOwner",
                host as? Any,
            ),
            Triple(
                "androidx.savedstate.ViewTreeSavedStateRegistryOwner",
                "androidx.savedstate.SavedStateRegistryOwner",
                host as? Any,
            ),
            Triple(
                "androidx.lifecycle.ViewTreeViewModelStoreOwner",
                "androidx.lifecycle.ViewModelStoreOwner",
                host as? Any,
            ),
        )
        var ok = 0
        attempts.forEach { (ownerCls, ifaceCls, owner) ->
            if (owner == null) return@forEach
            runCatching {
                val cls = Class.forName(ownerCls)
                val iface = Class.forName(ifaceCls)
                cls.getMethod("set", android.view.View::class.java, iface).invoke(null, root, owner)
                ok += 1
            }
        }
        if (ok == 0) error("三个 owner 都设置失败")
    }
'''


def main():
    s = open(P, encoding="utf-8").read()
    if "attachViewTreeOwners" in s:
        print("already patched")
        return
    if ANCHOR not in s:
        print("anchor missing")
        return
    s = s.replace(ANCHOR, ADD, 1)
    idx = s.rstrip().rfind("\n}")
    s = s[:idx] + "\n" + HELPER + s[idx:]
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("ViewTree owners wired")


if __name__ == "__main__":
    main()
