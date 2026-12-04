#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R40：TRANSACTION_* 常量在新版 AIDL 位于接口类，旧版在 $Stub 里 —— 两个都要试。

证据：模拟器（API 35）上 INotificationManager$Stub.declaredFields 只剩 1 个
TRANSACTION_ 字段，导致 Toast/通知方法全部读不到 → 通知 Hook 只接管 1 个方法。
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "systemservice", "NotificationBridge.kt")

OLD = '''        val stub = HiddenApi.forName("android.app.INotificationManager\\$Stub")
            ?: return Result(false, "找不到 INotificationManager\\$Stub")'''

NEW = '''        // 新版 AIDL（Android 13+）把 TRANSACTION_* 放在接口上，旧版放在 $Stub 里
        val stub = HiddenApi.forName("android.app.INotificationManager")
            ?: HiddenApi.forName("android.app.INotificationManager\\$Stub")
            ?: return Result(false, "找不到 INotificationManager 接口")'''


def main():
    s = open(P, encoding="utf-8").read()
    if "新版 AIDL（Android 13+）" in s:
        print("already patched")
        return
    if OLD not in s:
        # 退一步：按行定位
        lines = s.split("\n")
        idx = None
        for i, ln in enumerate(lines):
            if 'HiddenApi.forName("android.app.INotificationManager' in ln:
                idx = i
                break
        if idx is None:
            print("anchor not found")
            return
        end = idx
        for j in range(idx, min(idx + 4, len(lines))):
            if "return Result(false" in lines[j]:
                end = j
                break
        lines[idx:end + 1] = [
            "        // 新版 AIDL（Android 13+）把 TRANSACTION_* 放在接口上，旧版放在 $Stub 里",
            '        val stub = HiddenApi.forName("android.app.INotificationManager")',
            '            ?: HiddenApi.forName("android.app.INotificationManager\\$Stub")',
            '            ?: return Result(false, "找不到 INotificationManager 接口")',
        ]
        open(P, "w", encoding="utf-8", newline="\n").write("\n".join(lines))
        print("patched by line replacement at", idx + 1)
        return
    s = s.replace(OLD, NEW, 1)
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("patched by exact match")


if __name__ == "__main__":
    main()
