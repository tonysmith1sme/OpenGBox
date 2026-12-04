#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""R29：给 ProbeActivity 加一个 adb 可直连的容器导入入口（真机验证用）。"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "app", "src", "main", "java", "com", "tony", "opengbox",
                 "ProbeActivity.kt")

ANCHOR = """    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
"""

INJECT = """    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 真机验证入口（R29）：adb 直接触发容器导入，绕开文件选择器
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.import <apk 绝对路径>
        val importPath = intent?.getStringExtra("probe.import")
        if (!importPath.isNullOrEmpty()) {
            runGuestImport(importPath)
            return
        }
"""

METHOD = """
    /** 把指定 APK 导入容器（供 device_verify / 手工 adb 触发）。 */
    private fun runGuestImport(path: String) {
        Thread {
            val outcome = runCatching {
                kotlinx.coroutines.runBlocking {
                    com.tony.opengbox.core.ContainerEngine.get(this@ProbeActivity)
                        .installer.installFile(java.io.File(path))
                }
            }
            com.tony.opengbox.core.engine.logger.Logger.i("probe.import: $outcome")
            runOnUiThread { finish() }
        }.start()
    }
"""


def main():
    s = open(P, encoding="utf-8").read()
    if "probe.import" in s:
        print("already patched")
        return
    if ANCHOR not in s:
        print("anchor missing")
        return
    s = s.replace(ANCHOR, INJECT, 1)
    # 方法插到类末尾最后一个右花括号前
    idx = s.rstrip().rfind("\n}")
    s = s[:idx] + "\n" + METHOD + s[idx:]
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("ProbeActivity patched with probe.import")


if __name__ == "__main__":
    main()
