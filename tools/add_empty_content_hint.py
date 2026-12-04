#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R47：guest 没有内容时的兜底诊断页。

现状：Vending 的 onCreate 走完（ok=true、resumed）但 content 里只有 ViewStub，
即它没有 setContentView/setContent。屏幕是一片背景色，没有任何信息可判断。

做法：start() 末尾检查 guest 的内容视图，若为空则在容器上叠一层诊断文字
（应用名、组件、生命周期、关键 step），让"容器在工作、目标应用没渲染"这件事可见。
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

ANCHOR = '            steps += "宸插祵鍏?guest 瑙嗗浘锛堝鏂规ā寮忚繍琛屼腑锛?'

FALLBACK = '''
    /**
     * guest 没有创建任何内容视图时的兜底：在容器上显示诊断文字。
     *
     * 真实场景：microG Vending 的 onCreate 完成、Activity 处于 resumed，
     * 但 content 里只有 ViewStub（说明它没 setContent）。此时屏幕是纯背景色，
     * 没有任何可判断的信息 —— 这里把诊断信息显示出来。
     */
    private fun showEmptyContentHint(container: android.view.ViewGroup, app: com.tony.opengbox.core.engine.model.InstalledApp) {
        runCatching {
            val ctx = host
            val text = android.widget.TextView(ctx).apply {
                setPadding(48, 120, 48, 48)
                textSize = 15f
                setTextColor(0xFFE6E1E5.toInt())
                setBackgroundColor(0xFF1B1B1F.toInt())
                text = buildString {
                    appendLine("容器已就绪，但目标应用没有渲染界面")
                    appendLine()
                    appendLine("应用：" + app.label + "（" + app.packageName + "）")
                    appendLine("组件：" + (guest?.javaClass?.name ?: "?"))
                    appendLine("Activity 状态：resumed，内容视图为空")
                    appendLine()
                    appendLine("可能原因：")
                    appendLine("· 该应用把首屏放在 startActivity 路由后的另一个 Activity")
                    appendLine("· 首屏依赖 Google Play 服务连接（microG 未连通）")
                    appendLine("· 使用了容器尚未支持的 UI 通道")
                    appendLine()
                    appendLine("容器诊断（最近步骤）：")
                    steps.takeLast(8).forEach { appendLine("· " + it) }
                }
            }
            container.addView(
                text,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            )
            steps += "内容为空 -> 已显示诊断页"
            LoggerCompat.i("guest 内容为空，已显示诊断页: " + app.packageName)
        }
    }

    private object LoggerCompat {
        fun i(message: String) = com.tony.opengbox.core.engine.logger.Logger.i(message)
    }
'''


def main():
    s = open(P, encoding="utf-8").read()
    if "showEmptyContentHint" in s:
        print("already patched")
        return
    # 1) 在类末尾插入方法
    idx = s.rstrip().rfind("\n}")
    s = s[:idx] + "\n" + FALLBACK + s[idx:]
    # 2) 在 start() 成功返回前调用（用稳定的 ASCII 锚点：fail 分行不行，用 outcome 构造）
    anchor = '            Outcome(true, "'
    if anchor in s:
        s = s.replace(
            anchor,
            '            if ((guest?.window?.decorView as? android.view.ViewGroup)?.let { decorGroup ->\n'
            '                    (0 until decorGroup.childCount).count { decorGroup.getChildAt(it) !is android.view.ViewStub }\n'
            '                } ?: 0) == 0) {\n'
            '                showEmptyContentHint(container, app)\n'
            '            }\n' + anchor,
            1,
        )
        print("hint wired into start()")
    else:
        print("outcome anchor missing")
    open(P, "w", encoding="utf-8", newline="\n").write(s)


if __name__ == "__main__":
    main()
