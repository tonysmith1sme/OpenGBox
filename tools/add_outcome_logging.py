#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R31：把 guest 启动 outcome 与 steps 写进引擎日志（真机定位黑屏用）。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "proxy", "ProxyActivity.kt")

ANCHOR = "        if (!outcome.ok) {"

ADD = (
    '        Logger.i("start outcome ok=" + outcome.ok + " msg=" + outcome.message)\n'
    '        outcome.steps.forEach { Logger.i("  step: " + it) }\n'
)


def main():
    s = open(P, encoding="utf-8").read()
    if "start outcome ok=" in s:
        print("already patched")
        return
    if ANCHOR not in s:
        print("anchor missing")
        return
    s = s.replace(ANCHOR, ADD + ANCHOR, 1)
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("outcome logging added")


if __name__ == "__main__":
    main()
