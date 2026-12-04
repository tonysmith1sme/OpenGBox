#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R52：保证 guest Activity 的 mInstrumentation 非 null。

读法改为直接反射字段 `Activity.mInstrumentation`（getInstrumentation() 是隐藏方法，
在 API 28+ 可能取不到）；并在 attach 之后兜底注入。
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

OLD_HOST_INSTR = '''    private fun hostInstrumentation(): Instrumentation? = runCatching {
        Activity::class.java.getMethod("getInstrumentation").invoke(host) as? Instrumentation
    }.getOrNull()'''

NEW_HOST_INSTR = '''    private fun hostInstrumentation(): Instrumentation? = runCatching {
        // 直接读字段：getInstrumentation() 是隐藏方法，部分 API 上反射取不到
        val f = Activity::class.java.getDeclaredField("mInstrumentation")
        f.isAccessible = true
        f.get(host) as? Instrumentation
    }.getOrNull()'''

ANCHOR = '            attach(activity, instance.context, info, intent)'

ADD = '''            attach(activity, instance.context, info, intent)

            // 兜底：mInstrumentation 为 null 时 guest 的 startActivity 会 NPE
            // （android.app.Instrumentation.execStartActivity ... on a null object reference）
            runCatching {
                val f = Activity::class.java.getDeclaredField("mInstrumentation")
                f.isAccessible = true
                if (f.get(activity) == null) {
                    val fallback = hostInstrumentation() ?: Instrumentation()
                    f.set(activity, fallback)
                    steps += "mInstrumentation 兜底注入：" + fallback.javaClass.simpleName
                } else {
                    steps += "mInstrumentation 已就位"
                }
            }.onFailure { steps += "mInstrumentation 注入失败：" + it.javaClass.simpleName }'''


def main():
    s = open(P, encoding="utf-8").read()
    changed = False
    if OLD_HOST_INSTR in s:
        s = s.replace(OLD_HOST_INSTR, NEW_HOST_INSTR, 1)
        changed = True
        print("hostInstrumentation -> field read")
    else:
        print("hostInstrumentation anchor missing")

    if "mInstrumentation 兜底注入" not in s:
        if ANCHOR in s:
            s = s.replace(ANCHOR, ADD, 1)
            print("attach fallback injection added")
            changed = True
        else:
            print("attach anchor missing")

    if changed:
        open(P, "w", encoding="utf-8", newline="\n").write(s)
        print("written")


if __name__ == "__main__":
    main()
