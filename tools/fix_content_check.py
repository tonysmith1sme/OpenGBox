#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R48：诊断触发点改到 android.R.id.content，并打印其真实子 View。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

OLD_START = "            val contentChildren = (guest?.window?.decorView as? android.view.ViewGroup)?.let { g ->"

NEW = '''            val contentView = guest?.window?.decorView?.findViewById<android.view.ViewGroup>(android.R.id.content)
            val contentChildren = contentView?.childCount ?: 0
            val contentNames = contentView?.let { g ->
                (0 until g.childCount).joinToString(",") { g.getChildAt(it).javaClass.simpleName }
            } ?: "none"
            LoggerCompat.i(
                "content 视图: children=" + contentChildren + " [" + contentNames + "]",
            )
            steps += "content 视图: " + contentChildren + " 个子节点 [" + contentNames + "]"
            if (contentChildren <= 1 && contentNames.contains("ViewStub")) {
                showEmptyContentHint(container, app)
            }
'''


def main():
    lines = open(P, encoding="utf-8").read().split("\n")
    start = None
    for i, l in enumerate(lines):
        if OLD_START in l:
            start = i
            break
    if start is None:
        print("anchor missing")
        return
    # 找到旧块的结束（`if (contentChildren == 0) {` 到其后 `}`）
    end = None
    for j in range(start, min(start + 10, len(lines))):
        if "showEmptyContentHint(container, app)" in lines[j]:
            end = j + 1
            break
    if end is None:
        print("block end missing")
        return
    out = lines[:start] + NEW.rstrip("\n").split("\n") + lines[end:]
    open(P, "w", encoding="utf-8", newline="\n").write("\n".join(out))
    print("content diagnostics installed at line", start + 1)


if __name__ == "__main__":
    main()
