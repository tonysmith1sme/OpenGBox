#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R28 真机修复：HiddenApi 增加纯反射降级路径（设备上没有 Unsafe 时仍可用）。"""

import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony",
                 "opengbox", "core", "engine", "reflect", "HiddenApi.kt")

OLD_GET_STATIC = '''    fun getStaticObject(clazz: Class<*>, name: String): Any? {
        val field = runCatching { clazz.getDeclaredField(name) }.getOrNull() ?: return null
        return runCatching {
            val base = staticFieldBase!!.invoke(unsafe, field)
            val offset = staticFieldOffset!!.invoke(unsafe, field) as Long
            getObject!!.invoke(unsafe, base, offset)
        }.getOrNull()
    }'''

NEW_GET_STATIC = '''    fun getStaticObject(clazz: Class<*>, name: String): Any? {
        val field = runCatching { clazz.getDeclaredField(name) }.getOrNull() ?: return null
        // 1) Unsafe 快路径（设备支持时最快）
        val viaUnsafe = runCatching {
            val base = staticFieldBase!!.invoke(unsafe, field)
            val offset = staticFieldOffset!!.invoke(unsafe, field) as Long
            getObject!!.invoke(unsafe, base, offset)
        }.getOrNull()
        if (viaUnsafe != null) return viaUnsafe
        // 2) 纯反射降级：部分设备/ROM 拿不到 sun.misc.Unsafe，但字段反射仍然可用
        return runCatching {
            field.isAccessible = true
            field.get(null)
        }.getOrNull()
    }'''

OLD_SET_STATIC = '''    fun setStaticObject(clazz: Class<*>, name: String, value: Any?): Boolean {
        val field = runCatching { clazz.getDeclaredField(name) }.getOrNull() ?: return false
        return runCatching {
            val base = staticFieldBase!!.invoke(unsafe, field)
            val offset = staticFieldOffset!!.invoke(unsafe, field) as Long
            putObject!!.invoke(unsafe, base, offset, value)
            true
        }.getOrDefault(false)
    }'''

NEW_SET_STATIC = '''    fun setStaticObject(clazz: Class<*>, name: String, value: Any?): Boolean {
        val field = runCatching { clazz.getDeclaredField(name) }.getOrNull() ?: return false
        val viaUnsafe = runCatching {
            val base = staticFieldBase!!.invoke(unsafe, field)
            val offset = staticFieldOffset!!.invoke(unsafe, field) as Long
            putObject!!.invoke(unsafe, base, offset, value)
            true
        }.getOrDefault(false)
        if (viaUnsafe) return true
        return runCatching {
            field.isAccessible = true
            field.set(null, value)
            true
        }.getOrDefault(false)
    }'''

OLD_GET_INSTANCE = '''        return runCatching {
            val offset = objectFieldOffset!!.invoke(unsafe, field) as Long
            getObject!!.invoke(unsafe, target, offset)
        }.getOrNull()
    }'''

NEW_GET_INSTANCE = '''        val viaUnsafe = runCatching {
            val offset = objectFieldOffset!!.invoke(unsafe, field) as Long
            getObject!!.invoke(unsafe, target, offset)
        }.getOrNull()
        if (viaUnsafe != null) return viaUnsafe
        return runCatching {
            field.isAccessible = true
            field.get(target)
        }.getOrNull()
    }'''

OLD_SET_INSTANCE = '''        return runCatching {
            val offset = objectFieldOffset!!.invoke(unsafe, field) as Long
            putObject!!.invoke(unsafe, target, offset, value)
            true
        }.getOrDefault(false)
    }'''

NEW_SET_INSTANCE = '''        val viaUnsafe = runCatching {
            val offset = objectFieldOffset!!.invoke(unsafe, field) as Long
            putObject!!.invoke(unsafe, target, offset, value)
            true
        }.getOrDefault(false)
        if (viaUnsafe) return true
        return runCatching {
            field.isAccessible = true
            field.set(target, value)
            true
        }.getOrDefault(false)
    }'''


def main():
    s = open(P, encoding="utf-8").read()
    before = s
    for old, new in ((OLD_GET_STATIC, NEW_GET_STATIC), (OLD_SET_STATIC, NEW_SET_STATIC),
                     (OLD_GET_INSTANCE, NEW_GET_INSTANCE), (OLD_SET_INSTANCE, NEW_SET_INSTANCE)):
        if old not in s:
            print("MISS:", old.splitlines()[0].strip())
        s = s.replace(old, new)
    if s != before:
        open(P, "w", encoding="utf-8", newline="\n").write(s)
        print("HiddenApi patched with reflection fallback")
    else:
        print("nothing changed")


if __name__ == "__main__":
    main()
