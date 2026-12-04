#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R30：guest onCreate 期间的"跨进程身份校验失败"降级为非致命。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

OLD = '''            invokeLifecycle(activity, "onCreate", Bundle::class.java to null)'''

NEW = '''            // guest 首次进入系统服务时，可能因"调用方身份"被系统拒绝（真机典型：
            // NotificationManagerService.checkCallerIsSameApp → Toast 抛 RemoteException）。
            // 这类失败属于容器环境固有落差，不该让整页失败——记录并继续，交由
            // notification 服务改写（NotificationBridge）逐步收敛。
            val createError = runCatching {
                invokeLifecycle(activity, "onCreate", Bundle::class.java to null)
            }.exceptionOrNull()
            if (createError != null) {
                val root = generateSequence(createError as Throwable?) { it.cause }.last()
                if (isIdentityFailure(root)) {
                    steps += "非致命：onCreate 期间身份校验失败（${root.javaClass.simpleName}: ${root.message?.take(120)}），继续"
                } else {
                    throw createError
                }
            }'''

METHOD = '''
    /** 判断是否是"跨进程身份校验"类失败（容器环境固有问题，非 guest 代码 bug）。 */
    private fun isIdentityFailure(t: Throwable): Boolean {
        val chain = generateSequence(t as Throwable?) { it.cause }.toList()
        return chain.any { e ->
            val name = e.javaClass.name
            val msg = e.message?.lowercase().orEmpty()
            name.contains("RemoteException") ||
                name.contains("SecurityException") ||
                msg.contains("checkcallerissameapp") ||
                msg.contains("enqueuetoast") ||
                msg.contains("not allowed to")
        }
    }
'''


def main():
    s = open(P, encoding="utf-8").read()
    if "isIdentityFailure" in s:
        print("already patched")
        return
    if OLD not in s:
        print("anchor missing")
        return
    s = s.replace(OLD, NEW, 1)
    # 方法插到类末尾
    idx = s.rstrip().rfind("\n}")
    s = s[:idx] + "\n" + METHOD + s[idx:]
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("GuestActivityHost: identity failure downgraded")


if __name__ == "__main__":
    main()
