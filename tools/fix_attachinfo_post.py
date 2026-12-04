#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R33：把 AttachInfo 分发改为"宿主 attach 完成后执行"并输出结果日志。

真机事实：resume() 里直接取宿主 decorView 的 mAttachInfo 可能仍为 null（宿主窗口还没 attach），
所以用 decorView.post{} 延到下一帧；同时用 Logger 打出结果（steps 只在失败页可见）。
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

NEW_RESUME = '''    fun resume() {
        guard { guest?.let { invokeLifecycle(it, "onResume") } }
        val view = pendingAttachView ?: return
        pendingAttachView = null
        // 宿主窗口可能此刻还没 attach（mAttachInfo=null），用 post 延到下一帧再分发。
        val hostDecor = host.window?.decorView
        if (hostDecor == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("ATTACH 跳过：宿主 decorView 为空")
            return
        }
        hostDecor.post {
            runCatching {
                val attachInfo = com.tony.opengbox.core.engine.reflect.HiddenApi
                    .getInstanceObject(hostDecor, "mAttachInfo")
                if (attachInfo == null) {
                    com.tony.opengbox.core.engine.logger.Logger.i("ATTACH 失败：宿主 mAttachInfo 仍为 null")
                    steps += "ATTACH: 宿主 mAttachInfo 仍为 null"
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
                    com.tony.opengbox.core.engine.logger.Logger.i(
                        "ATTACH ok: " + view.javaClass.simpleName + " " + view.width + "x" + view.height,
                    )
                    steps += "ATTACH ok（接入宿主绘制链路）"
                }
            }.onFailure {
                com.tony.opengbox.core.engine.logger.Logger.i("ATTACH 异常: " + it.javaClass.simpleName + ": " + it.message)
                steps += "ATTACH 异常: " + it.javaClass.simpleName
            }
        }
    }
'''


def main():
    lines = open(P, encoding="utf-8").read().split("\n")
    start = None
    for i, ln in enumerate(lines):
        if ln.strip() == "fun resume() {":
            start = i
            break
    if start is None:
        print("resume() not found")
        return
    end = None
    for j in range(start + 1, len(lines)):
        s = lines[j]
        if s.startswith("    fun ") or s.startswith("    private fun ") or s.startswith("    override fun "):
            end = j
            break
    if end is None:
        print("resume() end not found")
        return
    out = lines[:start] + NEW_RESUME.rstrip("\n").split("\n") + [""] + lines[end:]
    open(P, "w", encoding="utf-8", newline="\n").write("\n".join(out))
    print("resume() rewritten (post + logging), replaced lines", start + 1, "..", end)


if __name__ == "__main__":
    main()
