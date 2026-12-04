#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R2：把 hook/ 里的类按 GBox 的分层归位。

GBox 对应包（反编译取证）：
  com.vlite.sdk.reflect        → 隐藏 API 反射桥（339 个类）
  com.vlite.sdk.systemservice  → 系统服务 Hook（5 个类 + p000 里的实现）
  com.vlite.sdk.servicehook    → Binder 包装/解包（10 个类）

迁移：
  hook/HiddenApi.kt         → engine/reflect/HiddenApi.kt
  hook/GuestIntentRouter.kt → engine/systemservice/GuestIntentRouter.kt
  hook/BinderTap.kt         → engine/servicehook/BinderTap.kt
  hook/AmHook.kt            留在原包（Gateway 类，R3 与 ActivityThread 改造一起动）

同步修正引用（imports / 全限定名）。
"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE_SRC = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java")
TEST_SRC = os.path.join(ROOT, "OpenGBox-app", "core", "src", "test", "java")

BASE = "com.tony.opengbox.core"

MOVES = [
    # (旧相对路径, 新相对路径, 新包名)
    ("hook/HiddenApi.kt", "engine/reflect/HiddenApi.kt", "com.tony.opengbox.core.engine.reflect"),
    ("hook/GuestIntentRouter.kt", "engine/systemservice/GuestIntentRouter.kt",
     "com.tony.opengbox.core.engine.systemservice"),
    ("hook/BinderTap.kt", "engine/servicehook/BinderTap.kt", "com.tony.opengbox.core.engine.servicehook"),
]

# 需要补 import 的符号：symbol -> 新包
SYMBOL_PKG = {
    "HiddenApi": "com.tony.opengbox.core.engine.reflect",
    "FrameworkProxy": "com.tony.opengbox.core.engine.reflect",
    "GuestIntentRouter": "com.tony.opengbox.core.engine.systemservice",
    "IntentSpec": "com.tony.opengbox.core.engine.systemservice",
    "IntentRoute": "com.tony.opengbox.core.engine.systemservice",
    "BinderTap": "com.tony.opengbox.core.engine.servicehook",
}

# 这些文件需要补 import（迁移发生地之外的引用方）
IMPORT_TARGETS = [
    os.path.join(CORE_SRC, BASE.replace('.', os.sep), "hook", "AmHook.kt"),
    os.path.join(CORE_SRC, BASE.replace('.', os.sep), "runtime", "NotificationBridge.kt"),
    os.path.join(CORE_SRC, BASE.replace('.', os.sep), "account", "AccountServiceInjector.kt"),
    os.path.join(CORE_SRC, BASE.replace('.', os.sep), "ContainerEngine.kt"),
    os.path.join(TEST_SRC, BASE.replace('.', os.sep), "GuestIntentRouterTest.kt"),
]


def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()


def write(p, s):
    os.makedirs(os.path.dirname(p), exist_ok=True)
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        f.write(s)


def move_one(rel_old, rel_new, new_pkg):
    src = os.path.join(CORE_SRC, BASE.replace('.', os.sep), rel_old)
    dst = os.path.join(CORE_SRC, BASE.replace('.', os.sep), rel_new)
    text = read(src)
    text = re.sub(r"^package\s+[\w.]+", "package " + new_pkg, text, count=1, flags=re.M)
    write(dst, text)
    os.remove(src)
    print("moved", rel_old, "->", rel_new)


def ensure_imports(path):
    if not os.path.exists(path):
        return
    text = read(path)
    if not text.startswith("package "):
        return
    body = text
    used = {s for s in SYMBOL_PKG if re.search(r"\b%s\b" % s, body)}
    if not used:
        return
    # 已经在同一包里的符号不需要 import（按文件自身包判断）
    pkg_line = re.search(r"^package\s+([\w.]+)", body, re.M)
    own_pkg = pkg_line.group(1) if pkg_line else ""
    needed = sorted({SYMBOL_PKG[s] for s in used if SYMBOL_PKG[s] != own_pkg})
    if not needed:
        return

    lines = body.split("\n")
    # 找 import 区域末尾
    last_import = -1
    for i, ln in enumerate(lines[:80]):
        if ln.startswith("import "):
            last_import = i
    existing = {ln.strip() for ln in lines[:120] if ln.startswith("import ")}
    add = ["import " + p for p in needed if ("import " + p) not in existing]
    if not add:
        return
    if last_import >= 0:
        lines[last_import + 1:last_import + 1] = add
    else:
        # 没有 import：插到 package 行后
        for i, ln in enumerate(lines[:20]):
            if ln.startswith("package "):
                lines[i + 1:i + 1] = [""] + add
                break
    write(path, "\n".join(lines))
    print("imports fixed:", os.path.basename(path), add)


def fix_qualified_names(path):
    """把 com.tony.opengbox.core.hook.<Moved> 这种全限定名换到新包。"""
    if not os.path.exists(path):
        return
    text = read(path)
    before = text
    for sym, pkg in SYMBOL_PKG.items():
        text = text.replace("com.tony.opengbox.core.hook." + sym, pkg + "." + sym)
    if text != before:
        write(path, text)
        print("qualified names fixed:", os.path.basename(path))


def main():
    for rel_old, rel_new, new_pkg in MOVES:
        move_one(rel_old, rel_new, new_pkg)

    # 全限定名替换：整个 core 源码树 + app 源码树
    for root in (CORE_SRC, TEST_SRC,
                 os.path.join(ROOT, "OpenGBox-app", "app", "src", "main", "java")):
        for dp, _, fns in os.walk(root):
            for fn in fns:
                if fn.endswith((".kt", ".java")):
                    fix_qualified_names(os.path.join(dp, fn))

    for p in IMPORT_TARGETS:
        ensure_imports(p)

    print("R2 done")


if __name__ == "__main__":
    main()
