#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R31：guest decorView 加入容器后手动 measure/layout（修真机黑屏）。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

OLD = '''            (decor.parent as? ViewGroup)?.removeView(decor)
            container.addView(
                decor,
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            steps += "宸插祵鍏?guest 瑙嗗浘锛堝鏂规ā寮忚繍琛屼腑锛?'''

NEW = '''            (decor.parent as? ViewGroup)?.removeView(decor)
            container.addView(
                decor,
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            // 真机黑屏根因：guest 的 decorView 仍绑定着它自己的 ViewRootImpl（不可见），
            // 被移进容器后不会自动 measure/layout，也不会被遍历绘制。
            // 这里手动布局到容器尺寸，并强制一次绘制。
            val width = container.width.takeIf { it > 0 }
                ?: host.resources.displayMetrics.widthPixels
            val height = container.height.takeIf { it > 0 }
                ?: host.resources.displayMetrics.heightPixels
            runCatching {
                decor.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(width, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(height, android.view.View.MeasureSpec.EXACTLY),
                )
                decor.layout(0, 0, width, height)
                decor.invalidate()
                val decorGroup = decor as? ViewGroup
                steps += "decor ${width}x$height → ${decor.width}x${decor.height}" +
                    " childCount=${decorGroup?.childCount ?: 0} vis=${decor.visibility}"
                decorGroup?.getChildAt(0)?.let { content ->
                    steps += "content: ${content.javaClass.simpleName} ${content.width}x${content.height} vis=${content.visibility}"
                }
            }
            steps += "宸插祵鍏?guest 瑙嗗浘锛堝鏂规ā寮忚繍琛屼腑锛?'''


def main():
    s = open(P, encoding="utf-8").read()
    if "decor.measure(" in s:
        print("already patched")
        return
    if OLD not in s:
        print("anchor missing")
        return
    s = s.replace(OLD, NEW, 1)
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("GuestActivityHost: manual measure/layout added")


if __name__ == "__main__":
    main()
