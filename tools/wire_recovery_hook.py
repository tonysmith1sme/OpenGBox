#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R37：容器级容错的"恢复钩子"。

问题：crash tolerance 吞掉主线程异常后，当前这条 layout/draw 消息已中断，
宿主首帧永远不会提交 → 系统 splash 一直挂着（截图就是这个现象）。

做法：注册一个恢复回调，吞异常后让当前容器页重新 requestLayout + invalidate。
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                    "core")
APP = os.path.join(ROOT, "OpenGBox-app", "app", "src", "main", "java", "com", "tony", "opengbox")

RECOVERY_FIELD = '''
    /** 容器异常被容忍后调用，用于让当前容器页重新绘制（否则宿主首帧可能永远不提交）。 */
    @Volatile
    var recoveryHook: (() -> Unit)? = null
'''


def patch_engine():
    p = os.path.join(CORE, "ContainerEngine.kt")
    s = open(p, encoding="utf-8").read()
    if "recoveryHook" in s:
        print("engine already has hook")
        return
    anchor = "    companion object {"
    if anchor not in s:
        print("engine anchor missing")
        return
    s = s.replace(anchor, RECOVERY_FIELD + "\n" + anchor, 1)
    open(p, "w", encoding="utf-8", newline="\n").write(s)
    print("engine: recoveryHook added")


def patch_proxy():
    p = os.path.join(CORE, "engine", "proxy", "ProxyActivity.kt")
    s = open(p, encoding="utf-8").read()
    if "recoveryHook =" in s:
        print("proxy already registers hook")
        return
    anchor = "        setContentView(root)"
    if anchor not in s:
        print("proxy anchor missing")
        return
    add = (
        "        setContentView(root)\n"
        "        // 容器异常被容忍后，让本页重新测量/绘制（否则宿主首帧可能不提交，停在系统 splash）\n"
        "        ContainerEngine.get(this).recoveryHook = {\n"
        "            runOnUiThread {\n"
        "                runCatching {\n"
        "                    window?.decorView?.requestLayout()\n"
        "                    window?.decorView?.invalidate()\n"
        "                    root.requestLayout()\n"
        "                    root.invalidate()\n"
        "                }\n"
        "            }\n"
        "        }\n"
    )
    s = s.replace(anchor, add, 1)
    open(p, "w", encoding="utf-8", newline="\n").write(s)
    print("proxy: hook registered")


def patch_app():
    p = os.path.join(APP, "OpenGBoxApp.kt")
    s = open(p, encoding="utf-8").read()
    if "recoveryHook?.invoke" in s:
        print("app already calls hook")
        return
    old = '''                Logger.w(
                    "已容忍容器异常（不杀进程）: " + error.javaClass.simpleName + ": " + error.message +
                        " thread=" + thread.name,
                )'''
    new = '''                Logger.w(
                    "已容忍容器异常（不杀进程）: " + error.javaClass.simpleName + ": " + error.message +
                        " thread=" + thread.name,
                )
                // 让容器页重新绘制：吞异常会中断当前 layout/draw 消息
                runCatching { ContainerEngine.get(this).recoveryHook?.invoke() }'''
    if old not in s:
        print("app anchor missing")
        return
    s = s.replace(old, new, 1)
    open(p, "w", encoding="utf-8", newline="\n").write(s)
    print("app: hook invoked on tolerated error")


if __name__ == "__main__":
    patch_engine()
    patch_proxy()
    patch_app()
