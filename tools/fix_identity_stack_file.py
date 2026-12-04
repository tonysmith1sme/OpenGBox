#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R35：把 guest onCreate 的身份校验失败栈写到文件（避免日志行被截断/转义）。"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

NEW = '''                if (isIdentityFailure(root)) {
                    // 完整栈落盘：日志行会被截断/转义，文件最可靠
                    runCatching {
                        val dir = java.io.File(host.filesDir, "diag").apply { mkdirs() }
                        val f = java.io.File(dir, "identity.log")
                        f.appendText(
                            System.currentTimeMillis().toString() + " " + root.javaClass.name +
                                ": " + root.message + "\\n" + root.stackTraceToString() + "\\n\\n",
                        )
                    }'''

PATTERN = re.compile(
    r"                if \(isIdentityFailure\(root\)\) \{\n(?:.*\n)*?                    \}\n",
    re.M,
)


def main():
    s = open(P, encoding="utf-8").read()
    if "identity.log" in s:
        print("already patched")
        return
    s2, n = PATTERN.subn(NEW + "\n", s, count=1)
    if n == 0:
        print("pattern not matched")
        return
    open(P, "w", encoding="utf-8", newline="\n").write(s2)
    print("identity stack -> file")


if __name__ == "__main__":
    main()
