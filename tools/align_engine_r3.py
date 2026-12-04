#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R3：把 runtime/ 的 guest 侧类搬进 engine/client，AmHook 搬进 engine/systemservice。

GBox 对应（反编译取证）：
  com.vlite.sdk.client        58 个类：guest 进程里与"服务端"通信的客户端
  com.vlite.sdk.application   22 个类：Instrumentation/Application 代理
  com.vlite.sdk.systemservice 5 个类：系统服务 Hook 入口（AmHook 属这里）

本脚本只做"位置"变更：
  1) 移动文件 + 改写 package
  2) 全库改写 `com.tony.opengbox.core.<oldpkg>.<Symbol>` 全限定引用
  3) 给仍以简单名引用这些符号的文件补 `import <newpkg>.*`
"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE_JAVA = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java")
CORE_TEST = os.path.join(ROOT, "OpenGBox-app", "core", "src", "test", "java")
APP_JAVA = os.path.join(ROOT, "OpenGBox-app", "app", "src", "main", "java")
BASE = "com.tony.opengbox.core"

CLIENT = "com.tony.opengbox.core.engine.client"
SYSSVC = "com.tony.opengbox.core.engine.systemservice"

MOVES = [
    ("runtime/GuestLoader.kt", "engine/client/GuestLoader.kt", CLIENT),
    ("runtime/GuestNativeLibs.kt", "engine/client/GuestNativeLibs.kt", CLIENT),
    ("runtime/GuestStorage.kt", "engine/client/GuestStorage.kt", CLIENT),
    ("runtime/DeviceEnvInjector.kt", "engine/client/DeviceEnvInjector.kt", CLIENT),
    ("runtime/ActivityThreadCompat.kt", "engine/client/ActivityThreadCompat.kt", CLIENT),
    ("hook/AmHook.kt", "engine/systemservice/AmHook.kt", SYSSVC),
]

# 符号 -> 新包（用于 import 修复）
SYMBOL_PKG = {
    "GuestLoader": CLIENT,
    "GuestNativeLibs": CLIENT,
    "GuestStorage": CLIENT,
    "DeviceEnvInjector": CLIENT,
    "ActivityThreadCompat": CLIENT,
    "AmHook": SYSSVC,
}

SKIP_DIRS = ("third_party",)


def walk_sources():
    for root in (CORE_JAVA, CORE_TEST, APP_JAVA):
        for dp, _, fns in os.walk(root):
            if any(s in dp for s in SKIP_DIRS):
                continue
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
    for sym, pkg in SYMBOL_PKG.items():
        # 旧包里的全限定名：runtime.* / hook.*
        text = re.sub(r"com\.tony\.opengbox\.core\.(runtime|hook)\." + sym + r"\b", pkg + "." + sym, text)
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
    needed = sorted({SYMBOL_PKG[s] for s in used if SYMBOL_PKG[s] != own_pkg})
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

    changed = 0
    for p in walk_sources():
        if rewrite_qualified(p):
            changed += 1
    print("qualified rewritten in", changed, "files")

    imported = 0
    for p in walk_sources():
        if ensure_imports(p):
            imported += 1
    print("imports added to", imported, "files")


if __name__ == "__main__":
    main()
