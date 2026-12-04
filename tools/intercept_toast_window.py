#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R43：拦截 Toast 窗口 —— GuestContext.getSystemService(WINDOW_SERVICE) 返回代理，
      对 TYPE_TOAST 的 addView 静默丢弃（不抛异常）。

为什么这么做：
- Android 12+ 的 Toast 直接用 WindowManager.addView 加 TYPE_TOAST 窗口；
- 系统据 getPackageName() 判断"调用方是否前台"，guest 包名必然不匹配 →
  WMS 抛 'Adding window failed' → 主线程未捕获 → 打断宿主 UI 线程 → 界面永不绘制；
- 改 getPackageName 会破坏 guest 内部包名语义（已验证），
  所以在 WindowManager 这一层精准拦掉 Toast 窗口。
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "context", "GuestContext.kt")

# 1) 新增字段/方法：在 getSystemService 里拦 WINDOW_SERVICE
ANCHOR = "    override fun getOpPackageName(): String = baseContext.packageName"

ADD = '''    override fun getOpPackageName(): String = baseContext.packageName

    /**
     * Toast 窗口拦截（真机/模拟器实测：Android 12+ 的 Toast 直接 addView TYPE_TOAST，
     * 系统认为 guest 包名不是前台 → 'Adding window failed' → 打断宿主 UI 线程）。
     *
     * 这里对 WINDOW_SERVICE 返回一个动态代理：TYPE_TOAST 的 addView 直接丢弃，
     * 其余调用原样转发。既不影响 guest 的包名语义，也不再打断 UI 线程。
     */
    override fun getSystemService(name: String): Any? {
        if (name != WINDOW_SERVICE) return super.getSystemService(name)
        val base = baseContext.getSystemService(name) ?: return null
        return runCatching { toastSafeWindowManager(base) }.getOrDefault(base)
    }

    private fun toastSafeWindowManager(base: Any): Any {
        val iface = Class.forName("android.view.WindowManager")
        return java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(iface),
        ) { _, method, args ->
            if (method.name == "addView" && args != null && args.isNotEmpty()) {
                val params = args.getOrNull(1) as? android.view.WindowManager.LayoutParams
                if (params != null && params.type == android.view.WindowManager.LayoutParams.TYPE_TOAST) {
                    // 丢弃 Toast 窗口：返回成功，不抛异常
                    return@newProxyInstance null
                }
            }
            runCatching { method.invoke(base, *(args ?: emptyArray())) }.getOrElse { t ->
                throw (if (t is java.lang.reflect.InvocationTargetException) t.targetException ?: t else t)
            }
        }
    }'''


def main():
    s = open(P, encoding="utf-8").read()
    if "toastSafeWindowManager" in s:
        print("already patched")
        return
    if ANCHOR not in s:
        print("anchor missing")
        return
    s = s.replace(ANCHOR, ADD, 1)
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("GuestContext: toast window interception added")


if __name__ == "__main__":
    main()
