#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R38：接管 enqueueToast —— Toast 窗口在容器里必然被系统拒绝（doesAddToastWindowRequireToken）。

真机/模拟器证据：Toast 的 addWindow 抛 'Adding window failed'，主线程未捕获 →
宿主 Activity 的 layout/draw 消息被打断，系统 splash 常驻（界面从此不再出现）。

处理：把 enqueueToast / cancelToast 一起接管，**直接应答成功、不转发给系统**
（Toast 消失，但容器不再崩溃、宿主界面正常）。这与容器里"通知由宿主代理"的策略一致。
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "systemservice", "NotificationBridge.kt")

OLD_LIST = '''    private val handled = listOf(
        "enqueueNotificationWithTag",
        "cancelNotificationWithTag",
    )'''

NEW_LIST = '''    private val handled = listOf(
        "enqueueNotificationWithTag",
        "cancelNotificationWithTag",
        // Toast 窗口在容器里会被系统拒绝（doesAddToastWindowRequireToken），
        // 未捕获会打断宿主 UI 线程 → 接管后直接应答，不转发。
        "enqueueToast",
        "cancelToast",
    )'''

OLD_WHEN = '''        return when (method) {'''

NEW_WHEN = '''        return when (method) {
            // Toast：容器内不显示，但必须"成功应答"，避免系统在 addWindow 处抛异常杀宿主 UI 线程
            "enqueueToast", "cancelToast" -> {
                runCatching {
                    reply?.writeNoException()
                }
                false
            }
'''


def main():
    s = open(P, encoding="utf-8").read()
    changed = 0
    if "enqueueToast" in s and "private val handled" in s and '"enqueueToast",' in s:
        print("handled list already has toast")
    elif OLD_LIST in s:
        s = s.replace(OLD_LIST, NEW_LIST, 1)
        changed += 1
    else:
        print("handled list anchor missing")

    if '"enqueueToast", "cancelToast" ->' in s:
        print("when branch already present")
    elif OLD_WHEN in s:
        s = s.replace(OLD_WHEN, NEW_WHEN, 1)
        changed += 1
    else:
        print("when anchor missing")

    if changed:
        open(P, "w", encoding="utf-8", newline="\n").write(s)
        print("NotificationBridge: toast intercepted, edits =", changed)


if __name__ == "__main__":
    main()
