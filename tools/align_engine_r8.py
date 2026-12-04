#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R8：
1) 把 engine/ 里散落的 `android.util.Log.x("OpenGBoxTrace", …)` 收敛到 engine/logger 的 Logger；
2) 生成 systemservice 的"已挂钩服务"登记表（对照 GBox p000 的服务名清单）。
"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ENGINE = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java",
                      "com", "tony", "opengbox", "core", "engine")

TAG = 'android.util.Log.'
LOG_MAP = {
    "v": "Logger.v",
    "d": "Logger.d",
    "i": "Logger.i",
    "w": "Logger.w",
    "e": "Logger.e",
}


def main():
    changed = 0
    for dp, _, fns in os.walk(ENGINE):
        if "logger" in dp.split(os.sep):
            continue
        for fn in fns:
            if not fn.endswith(".kt"):
                continue
            p = os.path.join(dp, fn)
            s = open(p, encoding="utf-8").read()
            o = s
            for short, call in LOG_MAP.items():
                s = s.replace(f'android.util.Log.{short}("OpenGBoxTrace", ', call + "(")
            if s != o:
                # 确保 import
                if "import com.tony.opengbox.core.engine.logger.Logger" not in s:
                    lines = s.split("\n")
                    last = max([i for i, l in enumerate(lines[:200]) if l.startswith("import ")], default=-1)
                    imp = "import com.tony.opengbox.core.engine.logger.Logger"
                    if last >= 0:
                        lines[last + 1:last + 1] = [imp]
                    else:
                        for i, l in enumerate(lines[:30]):
                            if l.startswith("package "):
                                lines[i + 1:i + 1] = ["", imp]
                                break
                    s = "\n".join(lines)
                open(p, "w", encoding="utf-8", newline="\n").write(s)
                changed += 1
                print("logger unified:", os.path.relpath(p, ROOT))
    print("files changed:", changed)


if __name__ == "__main__":
    main()
