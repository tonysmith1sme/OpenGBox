#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R31b：把 decor 诊断日志改成字符串拼接（避免 $ 插值被上层 shell 吃掉）。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")


def main():
    s = open(P, encoding="utf-8").read()
    if 'steps += "decor "' in s:
        print("already patched")
        return

    # 找到旧的 decor 日志两行（可能带被 shell 展开后的残骸）
    import re
    s2 = re.sub(
        r'steps \+= "decor[^"]*"\s*\n(\s*)group\?\.getChildAt\(0\)\?\.let \{ c ->\s*\n\s*steps \+= "content[^"]*"\s*\n\s*\}',
        'steps += "decor " + w + "x" + h + " -> " + decor.width + "x" + decor.height +\n'
        '                    " child=" + (group?.childCount ?: 0) + " vis=" + decor.visibility\n'
        '                group?.getChildAt(0)?.let { c ->\n'
        '                    steps += "content " + c.javaClass.simpleName + " " + c.width + "x" + c.height +\n'
        '                        " vis=" + c.visibility\n'
        '                }',
        s,
    )
    if s2 == s:
        print("regex did not match; dumping current decor lines:")
        for line in s.splitlines():
            if "decor" in line or "content" in line:
                print("   ", line.strip())
        return
    open(P, "w", encoding="utf-8", newline="\n").write(s2)
    print("decor logging rewritten with concatenation")


if __name__ == "__main__":
    main()
