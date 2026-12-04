#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R29：ProbeActivity 增加 probe.launch 入口（走 engine.runtime.launch 真实路径）。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "app", "src", "main", "java", "com", "tony", "opengbox",
                 "ProbeActivity.kt")

OLD = '''        val importPath = intent?.getStringExtra("probe.import")
        if (!importPath.isNullOrEmpty()) {
            runGuestImport(importPath)
            return
        }'''

NEW = '''        val importPath = intent?.getStringExtra("probe.import")
        if (!importPath.isNullOrEmpty()) {
            runGuestImport(importPath)
            return
        }
        // adb 无法启动 exported=false 的 SlotNActivity，这里提供与点图标等价的入口：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.launch <包名>
        val launchPkg = intent?.getStringExtra("probe.launch")
        if (!launchPkg.isNullOrEmpty()) {
            runGuestLaunch(launchPkg)
            return
        }'''

METHOD = '''
    /** 按包名启动容器内的应用（等价于首页点图标）。 */
    private fun runGuestLaunch(pkg: String) {
        val engine = com.tony.opengbox.core.ContainerEngine.get(this)
        val app = engine.registry.find(pkg)
        if (app == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("probe.launch: 容器里没有 $pkg")
            finish()
            return
        }
        val r = runCatching { engine.runtime.launch(app) }
        com.tony.opengbox.core.engine.logger.Logger.i("probe.launch: ${app.packageName} → $r")
        finish()
    }
'''


def main():
    s = open(P, encoding="utf-8").read()
    if "probe.launch" in s:
        print("already patched")
        return
    if OLD not in s:
        print("anchor missing")
        return
    s = s.replace(OLD, NEW, 1)
    idx = s.rstrip().rfind("\n}")
    s = s[:idx] + "\n" + METHOD + s[idx:]
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("ProbeActivity: probe.launch added")


if __name__ == "__main__":
    main()
