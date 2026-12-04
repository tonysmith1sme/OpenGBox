#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R7：把 trace/logger/event/annotation 四个辅助包建起来（对应 GBox 同名包）。"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE_JAVA = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java")
BASE_DIR = os.path.join(CORE_JAVA, "com", "tony", "opengbox", "core")
BASE = "com.tony.opengbox.core"

# BinderTrace.kt（TraceSink/TraceSettings/TracingBinder/TracingConnection）→ engine/trace
SRC = os.path.join(BASE_DIR, "engine", "gms", "proxy", "BinderTrace.kt")
DST = os.path.join(BASE_DIR, "engine", "trace", "BinderTrace.kt")


def main():
    text = open(SRC, encoding="utf-8").read()
    text = re.sub(r"^package\s+[\w.]+", "package " + BASE + ".engine.trace", text, count=1, flags=re.M)
    os.makedirs(os.path.dirname(DST), exist_ok=True)
    open(DST, "w", encoding="utf-8", newline="\n").write(text)
    os.remove(SRC)
    print("moved BinderTrace.kt -> engine/trace")

    # 全库：旧引用（engine.gms.proxy.TraceSink/TraceSettings/TracingBinder/TracingConnection）改到 engine.trace
    old = BASE + ".engine.gms.proxy"
    new = BASE + ".engine.trace"
    for sym in ("TraceSink", "TraceSettings", "TracingBinder", "TracingConnection"):
        pass
    changed = 0
    for dp, _, fns in os.walk(os.path.join(ROOT, "OpenGBox-app")):
        if os.sep + "build" + os.sep in dp or "third_party" in dp:
            continue
        for fn in fns:
            if not fn.endswith((".kt", ".java")):
                continue
            p = os.path.join(dp, fn)
            s = open(p, encoding="utf-8").read()
            o = s
            # 精确替换这四个符号的全限定引用与 import
            for sym in ("TraceSink", "TraceSettings", "TracingBinder", "TracingConnection"):
                s = re.sub(r"\b" + re.escape(old) + r"\." + sym + r"\b", new + "." + sym, s)
                s = s.replace("import " + old + "." + sym, "import " + new + "." + sym)
                s = s.replace("import " + old + ".*", "import " + old + ".*\nimport " + new + ".*")
            if s != o:
                open(p, "w", encoding="utf-8", newline="\n").write(s)
                changed += 1
    print("refs updated in", changed, "files")


if __name__ == "__main__":
    main()
