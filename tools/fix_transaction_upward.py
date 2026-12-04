#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R41：TRANSACTION_* 常量可能分散在 stub 的父类里（API 35 实测 $Stub 自己只有 1 个）。

做法：
1. HiddenApi 增加 getStaticIntUpward(clazz, name)：沿继承链找字段并 getInt；
2. NotificationBridge 的 codes 收集与诊断 dump 都改为沿继承链。
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                    "core")

HIDDEN = os.path.join(CORE, "engine", "reflect", "HiddenApi.kt")
NOTIF = os.path.join(CORE, "engine", "systemservice", "NotificationBridge.kt")

HELPER = '''
    /** 沿继承链读取 public static final int（AIDL 的 TRANSACTION_* 可能声明在父类）。 */
    fun getStaticIntUpward(clazz: Class<*>, name: String): Int? = fieldUpward(clazz, name)?.let { f ->
        runCatching {
            f.isAccessible = true
            f.getInt(null)
        }.getOrNull()
    }
'''


def patch_hidden():
    s = open(HIDDEN, encoding="utf-8").read()
    if "getStaticIntUpward" in s:
        print("HiddenApi already has helper")
        return
    idx = s.rfind("\n}")
    s = s[:idx] + "\n" + HELPER + s[idx:]
    open(HIDDEN, "w", encoding="utf-8", newline="\n").write(s)
    print("HiddenApi: getStaticIntUpward added")


def patch_notif():
    s = open(NOTIF, encoding="utf-8").read()
    old_codes = 'HiddenApi.getStaticInt(stub, "TRANSACTION_$name")?.let { codes[it] = name }'
    new_codes = 'HiddenApi.getStaticIntUpward(stub, "TRANSACTION_$name")?.let { codes[it] = name }'
    if old_codes in s:
        s = s.replace(old_codes, new_codes, 1)
        print("NotificationBridge: codes use upward lookup")
    else:
        print("codes line not found (maybe already patched)")

    # dump：沿父类链收集
    old_dump = '''            val names = stub.declaredFields
                .map { it.name }
                .filter { it.startsWith("TRANSACTION_") }
                .map { it.removePrefix("TRANSACTION_") }
                .sorted()'''
    new_dump = '''            val names = ArrayList<String>()
            var c: Class<*>? = stub
            while (c != null) {
                c.declaredFields.forEach { f ->
                    if (f.name.startsWith("TRANSACTION_")) names += f.name.removePrefix("TRANSACTION_")
                }
                c = c.superclass
            }
            names.sort()'''
    if old_dump in s:
        s = s.replace(old_dump, new_dump, 1)
        print("NotificationBridge: dump walks supertypes")
    else:
        print("dump block not found")

    open(NOTIF, "w", encoding="utf-8", newline="\n").write(s)


if __name__ == "__main__":
    patch_hidden()
    patch_notif()
