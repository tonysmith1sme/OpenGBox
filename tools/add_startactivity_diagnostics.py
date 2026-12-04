#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R50：诊断 guest 的 startActivity 与 isFinishing。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CTX = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                   "core", "engine", "context", "GuestContext.kt")
HOST = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                    "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

CTX_ANCHOR = "    override fun getClassLoader(): ClassLoader = guestClassLoader"

CTX_ADD = '''    // 诊断：确认 guest 是否真的发起跳转（Play Store 的 MainActivity 只做路由）
    override fun startActivity(intent: android.content.Intent) {
        com.tony.opengbox.core.engine.logger.Logger.i(
            "guest startActivity: " + (intent.component?.flattenToShortString() ?: "null") +
                " action=" + intent.action,
        )
        super.startActivity(intent)
    }

    override fun startActivity(intent: android.content.Intent, options: android.os.Bundle?) {
        com.tony.opengbox.core.engine.logger.Logger.i(
            "guest startActivity(opts): " + (intent.component?.flattenToShortString() ?: "null") +
                " action=" + intent.action,
        )
        super.startActivity(intent, options)
    }

''' + CTX_ANCHOR

HOST_ANCHOR = "            guest = activity"

HOST_ADD = '''            guest = activity
            LoggerCompat.i(
                "guest 状态: finishing=" + activity.isFinishing + " destroyed=" + activity.isDestroyed +
                    " hasWindow=" + (activity.window != null),
            )'''


def main():
    s = open(CTX, encoding="utf-8").read()
    if "guest startActivity:" not in s:
        if CTX_ANCHOR not in s:
            print("ctx anchor missing")
        else:
            s = s.replace(CTX_ANCHOR, CTX_ADD, 1)
            open(CTX, "w", encoding="utf-8", newline="\n").write(s)
            print("ctx: startActivity logging added")

    h = open(HOST, encoding="utf-8").read()
    if "guest 状态: finishing=" not in h:
        if HOST_ANCHOR not in h:
            print("host anchor missing")
        else:
            h = h.replace(HOST_ANCHOR, HOST_ADD, 1)
            open(HOST, "w", encoding="utf-8", newline="\n").write(h)
            print("host: isFinishing logging added")


if __name__ == "__main__":
    main()
