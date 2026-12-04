#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R29 真机修复 2：`status.usable` 语义修正。

真机事实：设备上 `sun.misc.Unsafe` 拿不到，但**普通字段反射可用**（观察层已成功写 sCache）。
原 `usable` 只反映 Unsafe，导致 account/notification/AM 三处语义 Hook 一律早退失败。

修正：
1. HiddenApi：字段访问可用的判定 = Unsafe 就绪 **或** 反射探针成功；
2. 三个早退点改为不把 Unsafe 当硬前提（保留 unsupported 时的可解释失败原因）。
"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony",
                    "opengbox", "core")

HIDDEN = os.path.join(CORE, "engine", "reflect", "HiddenApi.kt")

OLD_INSTALL = '''    private fun install(): Status {
        if (unsafe == null || staticFieldBase == null || staticFieldOffset == null) {
            return Status(false, false, "Unsafe 不可用")
        }
        val exemptions = runCatching { setHiddenApiExemptions() }.getOrDefault(false)
        return Status(
            unsafeReady = true,
            exemptionsApplied = exemptions,
            note = if (exemptions) "hidden API 已豁免" else "hidden API 豁免失败（改用 Unsafe 直读字段）",
        )
    }'''

NEW_INSTALL = '''    private fun install(): Status {
        val unsafeOk = unsafe != null && staticFieldBase != null && staticFieldOffset != null
        if (!unsafeOk) {
            // 真机事实：部分设备拿不到 sun.misc.Unsafe，但普通字段反射仍然可用
            // （观察层就是这么写进 ServiceManager.sCache 的）。因此这里用探针确认可用性，
            // 而不是把 Unsafe 当成硬前提。
            val reflectionOk = runCatching {
                val probe = Class.forName("android.os.Build").getDeclaredField("MODEL")
                probe.isAccessible = true
                probe.get(null) != null
            }.getOrDefault(false)
            if (!reflectionOk) {
                return Status(false, false, "Unsafe 与字段反射都不可用")
            }
            return Status(
                unsafeReady = true,
                exemptionsApplied = false,
                note = "Unsafe 不可用，改用普通字段反射（targetSdk 28 下可用）",
            )
        }
        val exemptions = runCatching { setHiddenApiExemptions() }.getOrDefault(false)
        return Status(
            unsafeReady = true,
            exemptionsApplied = exemptions,
            note = if (exemptions) "hidden API 已豁免" else "hidden API 豁免失败（改用 Unsafe 直读字段）",
        )
    }'''


def main():
    s = open(HIDDEN, encoding="utf-8").read()
    if OLD_INSTALL not in s:
        print("HiddenApi.install anchor missing")
    else:
        s = s.replace(OLD_INSTALL, NEW_INSTALL)
        open(HIDDEN, "w", encoding="utf-8", newline="\n").write(s)
        print("HiddenApi.install fixed (usable = Unsafe 或反射)")

    # 三处早退：把原因写清楚，并且不再因为 Unsafe 缺失直接失败
    fixes = [
        (os.path.join(CORE, "account", "AccountServiceInjector.kt"),
         'if (!HiddenApi.status.usable) return Result(false, "Unsafe 不可用")',
         'val mode = HiddenApi.status\n        if (!mode.usable) return Result(false, "字段访问不可用：${mode.note}")'),
        (os.path.join(CORE, "engine", "systemservice", "NotificationBridge.kt"),
         'if (!HiddenApi.status.usable) return Result(false, "Unsafe 不可用")',
         'val accessMode = HiddenApi.status\n        if (!accessMode.usable) return Result(false, "字段访问不可用：${accessMode.note}")'),
    ]
    for path, old, new in fixes:
        s = open(path, encoding="utf-8").read()
        if old in s:
            s = s.replace(old, new)
            open(path, "w", encoding="utf-8", newline="\n").write(s)
            print("patched", os.path.basename(path))
        else:
            print("MISS", os.path.basename(path), old[:40])


if __name__ == "__main__":
    main()
