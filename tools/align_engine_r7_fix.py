#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R7 收尾：给引用 trace 符号但没有 import 的文件补 import。"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "OpenGBox-app", "core", "src")
SYMS = ("TraceSink", "TraceSettings", "TracingBinder", "TracingConnection")
IMP = "import com.tony.opengbox.core.engine.trace.*"


def main():
    changed = 0
    for dp, _, fns in os.walk(SRC):
        for fn in fns:
            if not fn.endswith(".kt"):
                continue
            p = os.path.join(dp, fn)
            s = open(p, encoding="utf-8").read()
            if not any(re.search(r"\b" + s2 + r"\b", s) for s2 in SYMS):
                continue
            if IMP in s:
                continue
            if "package com.tony.opengbox.core.engine.trace" in s:
                continue
            lines = s.split("\n")
            last = max([i for i, l in enumerate(lines[:200]) if l.startswith("import ")], default=-1)
            if last >= 0:
                lines[last + 1:last + 1] = [IMP]
            else:
                for i, l in enumerate(lines[:30]):
                    if l.startswith("package "):
                        lines[i + 1:i + 1] = ["", IMP]
                        break
            open(p, "w", encoding="utf-8", newline="\n").write("\n".join(lines))
            changed += 1
            print("import added:", os.path.relpath(p, ROOT))
    print("files changed:", changed)


if __name__ == "__main__":
    main()
