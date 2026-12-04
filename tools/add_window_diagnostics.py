#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R45：诊断——容忍异常落盘栈 + 宿主窗口 attach 状态检查。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APP = os.path.join(ROOT, "OpenGBox-app", "app", "src", "main", "java", "com", "tony", "opengbox",
                   "OpenGBoxApp.kt")
PROXY = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                     "core", "engine", "proxy", "ProxyActivity.kt")


def patch_app():
    s = open(APP, encoding="utf-8").read()
    if "tolerated.log" in s:
        print("app already logs stack")
        return
    anchor = "                // 让容器页重新绘制：吞异常会中断当前 layout/draw 消息"
    add = '''                // 栈落盘：logcat 里看不到（异常被我们吞了），文件最可靠
                runCatching {
                    val dir = java.io.File(filesDir, "diag").apply { mkdirs() }
                    java.io.File(dir, "tolerated.log").appendText(
                        System.currentTimeMillis().toString() + " " + error.javaClass.name + ": " +
                            error.message + "\\n" + error.stackTraceToString() + "\\n\\n",
                    )
                }
'''
    if anchor not in s:
        print("app anchor missing")
        return
    s = s.replace(anchor, add + anchor, 1)
    open(APP, "w", encoding="utf-8", newline="\n").write(s)
    print("app: tolerated stack -> file")


def patch_proxy():
    s = open(PROXY, encoding="utf-8").read()
    if "窗口 attach 检查" in s:
        print("proxy already checks attach")
        return
    anchor = "        ContainerEngine.get(this).recoveryHook = {"
    add = '''        // 窗口 attach 检查：没有应用窗口时，屏幕上是壁纸/系统图层（之前所有"黑屏"都是这个）
        window.decorView.post {
            runCatching {
                Logger.i(
                    "窗口 attach 检查: attached=" + window.decorView.isAttachedToWindow +
                        " hasWindowFocus=" + window.decorView.hasWindowFocus() +
                        " w=" + window.decorView.width + " h=" + window.decorView.height +
                        " children=" + (window.decorView as? android.view.ViewGroup)?.childCount,
                )
            }
        }
'''
    if anchor not in s:
        print("proxy anchor missing")
        return
    s = s.replace(anchor, add + anchor, 1)
    open(PROXY, "w", encoding="utf-8", newline="\n").write(s)
    print("proxy: attach check added")


if __name__ == "__main__":
    patch_app()
    patch_proxy()
