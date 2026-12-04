#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R5：把 runtime/ 残余全部按 GBox 分层归位。

GBox 对应：
  com.vlite.sdk.proxy        28  ← 组件桩/代理页/槽位
  com.vlite.sdk.client       58  ← guest 实例
  com.vlite.sdk.jni         3   ← native 桥
  com.vlite.sdk.systemservice 5 ← 系统服务（通知/角标）
  com.vlite.sdk.servicehook  10 ← Binder 中转（crossproc）
"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE_JAVA = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java")
CORE_TEST = os.path.join(ROOT, "OpenGBox-app", "core", "src", "test", "java")
APP_JAVA = os.path.join(ROOT, "OpenGBox-app", "app", "src", "main", "java")
BASE = "com.tony.opengbox.core"

PROXY = "com.tony.opengbox.core.engine.proxy"
CLIENT = "com.tony.opengbox.core.engine.client"
JNI = "com.tony.opengbox.core.engine.jni"
SYSSVC = "com.tony.opengbox.core.engine.systemservice"
SH = "com.tony.opengbox.core.engine.servicehook"

MOVES = [
    # proxy
    ("runtime/ProxyActivity.kt", "engine/proxy/ProxyActivity.kt", PROXY),
    ("runtime/SlotProcesses.kt", "engine/proxy/SlotProcesses.kt", PROXY),
    ("runtime/ProcessSlotStore.kt", "engine/proxy/ProcessSlotStore.kt", PROXY),
    ("runtime/ContainerRuntime.kt", "engine/proxy/ContainerRuntime.kt", PROXY),
    # client
    ("runtime/GuestAppInstance.kt", "engine/client/GuestAppInstance.kt", CLIENT),
    # jni
    ("runtime/NativeIo.kt", "engine/jni/NativeIo.kt", JNI),
    ("runtime/GuestPathRules.kt", "engine/jni/GuestPathRules.kt", JNI),
    # systemservice
    ("runtime/NotificationBridge.kt", "engine/systemservice/NotificationBridge.kt", SYSSVC),
    ("runtime/BadgePusher.kt", "engine/systemservice/BadgePusher.kt", SYSSVC),
    ("runtime/ShortcutPublisher.kt", "engine/systemservice/ShortcutPublisher.kt", SYSSVC),
    # servicehook（crossproc 整个目录）
    ("runtime/crossproc/CrossProcProtocol.kt", "engine/servicehook/CrossProcProtocol.kt", SH),
    ("runtime/crossproc/ProcessAgent.kt", "engine/servicehook/ProcessAgent.kt", SH),
    ("runtime/crossproc/ContainerBrokerService.kt", "engine/servicehook/ContainerBrokerService.kt", SH),
    ("runtime/crossproc/CrossProcClient.kt", "engine/servicehook/CrossProcClient.kt", SH),
    ("runtime/crossproc/DeathWatch.kt", "engine/servicehook/DeathWatch.kt", SH),
]

SYMBOL_PKG = {
    "ProxyActivity": (("runtime",), PROXY),
    "SlotProcesses": (("runtime",), PROXY),
    "ProcessSlotStore": (("runtime",), PROXY),
    "ProcessSlotTable": (("runtime",), PROXY),
    "ContainerRuntime": (("runtime",), PROXY),
    "LaunchResult": (("runtime",), PROXY),
    "GuestAppInstance": (("runtime",), CLIENT),
    "GuestAppRuntime": (("runtime",), CLIENT),
    "NativeIo": (("runtime",), JNI),
    "GuestPathRules": (("runtime",), JNI),
    "NotificationBridge": (("runtime",), SYSSVC),
    "BadgePusher": (("runtime",), SYSSVC),
    "BadgeTargets": (("runtime",), SYSSVC),
    "ShortcutPublisher": (("runtime",), SYSSVC),
    "Shortcuts": (("runtime",), SYSSVC),
    "CrossProcProtocol": (("runtime.crossproc",), SH),
    "ProcessAgent": (("runtime.crossproc",), SH),
    "CrossProcessBroker": (("runtime.crossproc",), SH),
    "ContainerBrokerService": (("runtime.crossproc",), SH),
    "CrossProcClient": (("runtime.crossproc",), SH),
    "SelfServiceConnector": (("runtime.crossproc",), SH),
    "BinderCall": (("runtime.crossproc",), SH),
    "ServiceRoute": (("runtime.crossproc",), SH),
    "DeathWatchRegistry": (("runtime.crossproc",), SH),
    "DeathNotifierBinder": (("runtime.crossproc",), SH),
    "DeathNotifierCalls": (("runtime.crossproc",), SH),
    "DescriptorBinder": (("runtime.crossproc",), SH),
}


def walk():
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


def move(rel_old, rel_new, pkg):
    src = os.path.join(CORE_JAVA, BASE.replace(".", os.sep), rel_old)
    if not os.path.exists(src):
        print("skip (missing)", rel_old)
        return
    dst = os.path.join(CORE_JAVA, BASE.replace(".", os.sep), rel_new)
    text = read(src)
    text = re.sub(r"^package\s+[\w.]+", "package " + pkg, text, count=1, flags=re.M)
    write(dst, text)
    os.remove(src)
    print("moved", rel_old, "->", rel_new)


def rewrite(path):
    text = read(path)
    before = text
    for sym, (olds, new) in SYMBOL_PKG.items():
        for old in olds:
            text = re.sub(r"com\.tony\.opengbox\.core\." + re.escape(old) + r"\." + sym + r"\b",
                          new + "." + sym, text)
    if text != before:
        write(path, text)
        return True
    return False


def imports(path):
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
    have = {l.strip() for l in lines[:200] if l.startswith("import ")}
    add = ["import " + p + ".*" for p in needed if ("import " + p + ".*") not in have]
    if not add:
        return False
    last = max([i for i, l in enumerate(lines[:200]) if l.startswith("import ")], default=-1)
    if last >= 0:
        lines[last + 1:last + 1] = add
    else:
        for i, l in enumerate(lines[:30]):
            if l.startswith("package "):
                lines[i + 1:i + 1] = [""] + add
                break
    write(path, "\n".join(lines))
    return True


def main():
    for a, b, c in MOVES:
        move(a, b, c)

    # 空目录清理
    for d in ("runtime/crossproc",):
        p = os.path.join(CORE_JAVA, BASE.replace(".", os.sep), d)
        if os.path.isdir(p) and not os.listdir(p):
            os.rmdir(p)
            print("removed empty dir", d)

    print("qualified:", sum(1 for p in walk() if rewrite(p)))
    print("imports:", sum(1 for p in walk() if imports(p)))


if __name__ == "__main__":
    main()
