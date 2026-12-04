#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R5 收尾 2：修正遗留的 runtime.* 类名常量与测试 import。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE = os.path.join(ROOT, "OpenGBox-app", "core", "src")
APP = os.path.join(ROOT, "OpenGBox-app", "app", "src")

REPLACEMENTS = [
    ("com.tony.opengbox.core.runtime.NotificationRequest", "com.tony.opengbox.core.engine.systemservice.NotificationRequest"),
    ("com.tony.opengbox.core.runtime.crossproc.SlotService", "com.tony.opengbox.core.engine.servicehook.SlotService"),
    ("com.tony.opengbox.core.runtime.Slot", "com.tony.opengbox.core.engine.proxy.Slot"),
]


def main():
    changed = 0
    for root in (CORE, APP):
        for dp, _, fns in os.walk(root):
            for fn in fns:
                if not fn.endswith((".kt", ".java")):
                    continue
                p = os.path.join(dp, fn)
                s = open(p, encoding="utf-8").read()
                o = s
                for a, b in REPLACEMENTS:
                    s = s.replace(a, b)
                if s != o:
                    open(p, "w", encoding="utf-8", newline="\n").write(s)
                    changed += 1
                    print("fixed", os.path.relpath(p, ROOT))
    print("files changed:", changed)


if __name__ == "__main__":
    main()
