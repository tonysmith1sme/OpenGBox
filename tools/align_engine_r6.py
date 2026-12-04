#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R6：把剩余顶层包并入 engine/，完成 GBox 分层对齐。

GBox 对应（反编译取证）：
  com.vlite.sdk.gms      12  ← GMS 代理（完整性/账号/broker）
  com.vlite.sdk.compat   16  ← 版本/包管理兼容
  com.vlite.sdk.extension 3  ← 扩展能力（vpn 等）
  com.vlite.sdk.utils    36  ← 工具
  com.vlite.sdk.model    14  ← 模型
  com.vlite.sdk.jni       3  ← native 桥（R5 已完成）

映射（旧前缀 → 新前缀）：
  core.integrity   → core.engine.gms.proxy
  core.gmscompat   → core.engine.gms.compat
  core.gms         → core.engine.gms
  core.access      → core.engine.extension.access
  core.overlay     → core.engine.extension.overlay
  core.push        → core.engine.extension.push
  core.util        → core.engine.utils
  core.model       → core.engine.model
  core.antidetect  → core.engine.utils.antidetect

保留在顶层（与 GBox 宿主 app 对应，不属于容器引擎）：
  core.installer / core.storage / core.preset / core.store / core.account
  ↔ com.gbox.android.{installer,core,api}
"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE_JAVA = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java")
CORE_TEST = os.path.join(ROOT, "OpenGBox-app", "core", "src", "test", "java")
APP_JAVA = os.path.join(ROOT, "OpenGBox-app", "app", "src", "main", "java")
BASE_DIR = os.path.join(CORE_JAVA, "com", "tony", "opengbox", "core")
BASE = "com.tony.opengbox.core"

# 顺序很重要：先长前缀，避免 gms 把 gmscompat 吃掉
MAP = [
    ("integrity", "engine/gms/proxy"),
    ("gmscompat", "engine/gms/compat"),
    ("gms", "engine/gms"),
    ("access", "engine/extension/access"),
    ("overlay", "engine/extension/overlay"),
    ("push", "engine/extension/push"),
    ("util", "engine/utils"),
    ("model", "engine/model"),
    ("antidetect", "engine/utils/antidetect"),
]


def pkg(rel):
    return BASE + "." + rel.replace("/", ".")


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


def move_dirs():
    moved = 0
    for old_rel, new_rel in MAP:
        old_dir = os.path.join(BASE_DIR, old_rel.replace("/", os.sep))
        if not os.path.isdir(old_dir):
            continue
        for dp, _, fns in os.walk(old_dir):
            for fn in fns:
                if not fn.endswith((".kt", ".java")):
                    continue
                src = os.path.join(dp, fn)
                sub = os.path.relpath(dp, old_dir)
                dst_dir = os.path.join(BASE_DIR, new_rel.replace("/", os.sep))
                if sub != ".":
                    dst_dir = os.path.join(dst_dir, sub)
                dst = os.path.join(dst_dir, fn)
                text = read(src)
                # 包名：把旧包前缀整体换到新包
                text = re.sub(
                    r"^package\s+" + re.escape(pkg(old_rel)) + r"(\.[\w.]+)?",
                    lambda m: "package " + pkg(new_rel) + (m.group(1) or ""),
                    text, count=1, flags=re.M,
                )
                write(dst, text)
                os.remove(src)
                moved += 1
        # 删空目录
        for dp, dns, fns in os.walk(old_dir, topdown=False):
            if not os.listdir(dp):
                os.rmdir(dp)
        print("moved dir", old_rel, "->", new_rel)
    print("files moved:", moved)


def rewrite_refs():
    """改所有 import 语句与全限定引用（含引擎外的 app 模块与测试）。"""
    changed = 0
    for p in walk_sources():
        s = read(p)
        o = s
        for old_rel, new_rel in MAP:
            old_p = pkg(old_rel)
            new_p = pkg(new_rel)
            # import 行与全限定名都用同一个替换（带边界，避免 gms 吃掉 gmscompat）
            s = re.sub(re.escape(old_p) + r"(?![\w])", new_p, s)
        if s != o:
            write(p, s)
            changed += 1
    print("files rewritten:", changed)


def main():
    move_dirs()
    rewrite_refs()


if __name__ == "__main__":
    main()
