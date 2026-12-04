#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R39：ContainerEngine 里的 Hook 日志全部走 Logger（落盘可查）。"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "ContainerEngine.kt")


def main():
    s = open(P, encoding="utf-8").read()
    before = s.count("android.util.Log")
    # android.util.Log.i("OpenGBoxTrace", <rest>  ->  com.tony.opengbox.core.engine.logger.Logger.i(<rest>
    s = re.sub(
        r'android\.util\.Log\.i\(\s*"OpenGBoxTrace",\s*',
        'com.tony.opengbox.core.engine.logger.Logger.i(',
        s,
    )
    # lambda 里的 "$it" 模板在替换后仍是合法 Kotlin，无需处理
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("android.util.Log occurrences:", before, "->", s.count("android.util.Log"))


if __name__ == "__main__":
    main()
