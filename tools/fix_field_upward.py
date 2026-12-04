#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R33b：在 HiddenApi object 内部插入 fieldUpward（沿继承链查字段）。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "reflect", "HiddenApi.kt")

HELPER = [
    "",
    "    /** 沿继承链向上查找字段（含私有）。View.mAttachInfo 在 View 上，实例却是 DecorView。 */",
    "    private fun fieldUpward(start: Class<*>, name: String): java.lang.reflect.Field? {",
    "        var c: Class<*>? = start",
    "        while (c != null) {",
    "            val cur = c",
    "            val found = runCatching { cur!!.getDeclaredField(name) }.getOrNull()",
    "            if (found != null) return found",
    "            c = cur.superclass",
    "        }",
    "        return null",
    "    }",
    "",
]


def main():
    text = open(P, encoding="utf-8").read()
    if "fun fieldUpward(" in text:
        print("helper already present")
        return
    lines = text.split("\n")
    start = None
    for i, ln in enumerate(lines):
        if ln.startswith("object HiddenApi"):
            start = i
            break
    if start is None:
        print("object not found")
        return
    end = None
    for j in range(start + 1, len(lines)):
        if lines[j] == "}":
            end = j
            break
    if end is None:
        print("object end not found")
        return
    out = lines[:end] + HELPER + lines[end:]
    open(P, "w", encoding="utf-8", newline="\n").write("\n".join(out))
    print("helper inserted before line", end + 1)


if __name__ == "__main__":
    main()
