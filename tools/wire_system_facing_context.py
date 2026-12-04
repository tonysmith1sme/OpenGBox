#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R53b：把 SystemFacingContext 接进 attach（文件脚本，避免 shell 转义问题）。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

OLD = "            attach(activity, instance.context, info, intent)"

NEW = """            // 给 Activity 一个"面向系统"的 Context：getPackageName 返回宿主包名，
            // 否则 Toast/窗口的 "包名↔UID" 校验必然失败（tolerated.log 实测）。
            val facing = com.tony.opengbox.core.engine.context.SystemFacingContext(
                instance.context,
                host.packageName,
            )
            attach(activity, facing, info, intent)"""


def main():
    s = open(P, encoding="utf-8").read()
    if "SystemFacingContext" in s:
        print("already wired")
        return
    if OLD not in s:
        print("anchor missing")
        return
    s = s.replace(OLD, NEW, 1)
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("attach now uses SystemFacingContext")


if __name__ == "__main__":
    main()
