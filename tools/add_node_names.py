#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R42：TREE 诊断输出节点类名列表（判断 guest 到底建了哪些 View）。"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestRenderView.kt")

# 在 TREE 日志前插入节点名收集，并把结果拼到日志末尾
INSERT_BEFORE = "            com.tony.opengbox.core.engine.logger.Logger.i(\n                \"TREE frame=\""

COLLECT = '''            val names = ArrayList<String>()
            runCatching {
                fun collect(v: android.view.View, depth: Int) {
                    if (names.size < 12) names.add(v.javaClass.simpleName + "@" + depth)
                    if (v is android.view.ViewGroup) {
                        for (i in 0 until v.childCount) collect(v.getChildAt(i), depth + 1)
                    }
                }
                collect(guest, 0)
            }
'''


def main():
    s = open(P, encoding="utf-8").read()
    if "val names = ArrayList<String>()" in s:
        print("already patched")
        return
    if INSERT_BEFORE not in s:
        print("anchor missing")
        return
    s = s.replace(INSERT_BEFORE, COLLECT + INSERT_BEFORE, 1)
    # 把 names 拼进日志：找到 TREE 日志的结尾 "root=" 段
    s = s.replace(
        '" root=" + guest.width + "x" + guest.height,',
        '" root=" + guest.width + "x" + guest.height + " view=" + names.joinToString(","),',
        1,
    )
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("node names wired")


if __name__ == "__main__":
    main()
