#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R4：把宿主侧"服务端"与 Context 伪造链按 GBox 分层归位。

GBox 对应（反编译取证）：
  com.vlite.sdk.server/virtualservice  145 个类：Activity/Service/Provider 生命周期代理
  com.vlite.sdk.context                 39 个类：Context/PM 伪造链
  com.vlite.sdk.servicehook             10 个类：Binder 包装/解包

迁移：
  runtime/GuestActivityHost.kt  → engine/server/virtualservice/
  runtime/GuestServiceHost.kt   → engine/server/virtualservice/
  runtime/GuestProviderHost.kt  → engine/server/virtualservice/
  runtime/GuestContext.kt       → engine/context/
  integrity/BinderBridge.kt     → engine/servicehook/
"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE_JAVA = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java")
CORE_TEST = os.path.join(ROOT, "OpenGBox-app", "core", "src", "test", "java")
APP_JAVA = os.path.join(ROOT, "OpenGBox-app", "app", "src", "main", "java")
BASE = "com.tony.opengbox.core"

VS = "com.tony.opengbox.core.engine.server.virtualservice"
CTX = "com.tony.opengbox.core.engine.context"
SH = "com.tony.opengbox.core.engine.servicehook"

MOVES = [
    ("runtime/GuestActivityHost.kt", "engine/server/virtualservice/GuestActivityHost.kt", VS),
    ("runtime/GuestServiceHost.kt", "engine/server/virtualservice/GuestServiceHost.kt", VS),
    ("runtime/GuestProviderHost.kt", "engine/server/virtualservice/GuestProviderHost.kt", VS),
    ("runtime/GuestContext.kt", "engine/context/GuestContext.kt", CTX),
    ("integrity/BinderBridge.kt", "engine/servicehook/BinderBridge.kt", SH),
]

# 符号 -> (旧包, 新包)
SYMBOL_PKG = {
    "GuestActivityHost": (("runtime",), VS),
    "GuestServiceHost": (("runtime",), VS),
    "GuestProviderHost": (("runtime",), VS),
    "GuestContext": (("runtime",), CTX),
    "IdentityScope": (("integrity",), SH),
    "ParcelPatch": (("integrity",), SH),
    "RewritingBinder": (("integrity",), SH),
    "IntegrityForwarder": (("integrity",), SH),
}


def walk_sources():
    for root in (CORE_JAVA, CORE_TEST, APP_JAVA):
        for dp, _, fns in os.walk(root):
            for fn in fns:
                if fn.endswith((".kt", ".java")):
                    yield os.path.join(dp, fn)


def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()


def write(p, s):
    os.makedirs(os.path.dirname(p), exist_ok=True)
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        f.write(s)


def move(rel_old, rel_new, new_pkg):
    src = os.path.join(CORE_JAVA, BASE.replace(".", os.sep), rel_old)
    dst = os.path.join(CORE_JAVA, BASE.replace(".", os.sep), rel_new)
    text = read(src)
    text = re.sub(r"^package\s+[\w.]+", "package " + new_pkg, text, count=1, flags=re.M)
    write(dst, text)
    os.remove(src)
    print("moved", rel_old, "->", rel_new)


def rewrite_qualified(path):
    text = read(path)
    before = text
    for sym, (old_pkgs, new_pkg) in SYMBOL_PKG.items():
        for old in old_pkgs:
            text = re.sub(r"com\.tony\.opengbox\.core\." + old + r"\." + sym + r"\b", new_pkg + "." + sym, text)
    if text != before:
        write(path, text)
        return True
    return False


def ensure_imports(path):
    text = read(path)
    if not text.startswith("package "):
        return False
    own = re.search(r"^package\s+([\w.]+)", text, re.M)
    own_pkg = own.group(1) if own else ""
    used = {s for s in SYMBOL_PKG if re.search(r"\b" + s + r"\b", text)}
    needed = sorted({SYMBOL_PKG[s][1] for s in used if SYMBOL_PKG[s][1] != own_pkg})
    if not needed:
        return False
    lines = text.split("\n")
    existing = {ln.strip() for ln in lines[:150] if ln.startswith("import ")}
    add = ["import " + p + ".*" for p in needed if ("import " + p + ".*") not in existing]
    if not add:
        return False
    last = -1
    for i, ln in enumerate(lines[:150]):
        if ln.startswith("import "):
            last = i
    if last >= 0:
        lines[last + 1:last + 1] = add
    else:
        for i, ln in enumerate(lines[:30]):
            if ln.startswith("package "):
                lines[i + 1:i + 1] = [""] + add
                break
    write(path, "\n".join(lines))
    return True


def main():
    for rel_old, rel_new, pkg in MOVES:
        move(rel_old, rel_new, pkg)

    changed = sum(1 for p in walk_sources() if rewrite_qualified(p))
    print("qualified rewritten in", changed, "files")

    imported = sum(1 for p in walk_sources() if ensure_imports(p))
    print("imports added to", imported, "files")


if __name__ == "__main__":
    main()
