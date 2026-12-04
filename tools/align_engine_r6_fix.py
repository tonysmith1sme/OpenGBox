#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R6 收尾：把失效的 `import ...core.runtime.*` 换成 engine.client/engine.proxy。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ROOTS = [
    os.path.join(ROOT, "OpenGBox-app", "core", "src"),
    os.path.join(ROOT, "OpenGBox-app", "app", "src"),
]

OLD = "import com.tony.opengbox.core.runtime.*"
NEW = ("import com.tony.opengbox.core.engine.client.*\n"
       "import com.tony.opengbox.core.engine.proxy.*")


def main():
    changed = 0
    for root in ROOTS:
        for dp, _, fns in os.walk(root):
            for fn in fns:
                if not fn.endswith((".kt", ".java")):
                    continue
                p = os.path.join(dp, fn)
                s = open(p, encoding="utf-8").read()
                if OLD in s:
                    s = s.replace(OLD, NEW)
                    open(p, "w", encoding="utf-8", newline="\n").write(s)
                    changed += 1
                    print("fixed", os.path.relpath(p, ROOT))
    print("files changed:", changed)


if __name__ == "__main__":
    main()
