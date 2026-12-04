#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R34：GuestActivityHost 改用 GuestRenderView 绘制桥（宿主驱动 guest 绘制）。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

# 把"WindowManager 优先 + container.addView 回退"整段换成绘制桥
START = "            // 首选：让 guest Window 使用宿主的 WindowManager"
END_MARK = "            steps += \"宸插祵鍏?"


def main():
    s = open(P, encoding="utf-8").read()
    if "GuestRenderView(" in s:
        print("already patched")
        return
    start = s.find(START)
    if start < 0:
        print("start anchor missing")
        return
    # 从 start 到 "if (!addedByWindowManager) { ... }" 块结束
    tail = s.find("            if (!addedByWindowManager) {", start)
    if tail < 0:
        print("fallback block missing")
        return
    close = s.find("\n            }\n", tail)
    if close < 0:
        print("fallback block end missing")
        return
    end = close + len("\n            }\n")

    new_block = (
        "            // 绘制桥：由宿主驱动 guest 视图绘制（ViewRootImpl 遍历无法跨窗口驱动）\n"
        "            val render = GuestRenderView(host)\n"
        "            container.addView(\n"
        "                render,\n"
        "                ViewGroup.LayoutParams.MATCH_PARENT,\n"
        "                ViewGroup.LayoutParams.MATCH_PARENT,\n"
        "            )\n"
        "            render.guestView = decor\n"
        "            steps += \"绘制桥已接管（宿主 canvas 转发 guest 视图）\"\n"
    )
    s = s[:start] + new_block + s[end:]
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("render bridge wired")


if __name__ == "__main__":
    main()
