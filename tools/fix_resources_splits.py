#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
R44：资源加载加固 —— 把 base.apk 与所有 split 都 addAssetPath。

真机/模拟器证据：microG Services 启动在容器内抛
Resources$NotFoundException: Resource ID #0x7f080083
→ 只加载了 base.apk，split 里的资源在 guest 侧取不到。
"""

import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
P = os.path.join(ROOT, "OpenGBox-app", "core", "src", "main", "java", "com", "tony", "opengbox",
                 "core", "engine", "server", "virtualservice", "GuestActivityHost.kt")

OLD = '''    private fun buildResources(apk: File): Resources {
        val am = AssetManager::class.java.getDeclaredConstructor().newInstance()
        AssetManager::class.java
            .getMethod("addAssetPath", String::class.java)
            .invoke(am, apk.absolutePath)
        return Resources(am, host.resources.displayMetrics, host.resources.configuration)
    }'''

NEW = '''    /**
     * 构建 guest 的 Resources：**base.apk 与所有 split 都要加进去**。
     *
     * 之前只加了 base.apk，多 split 应用（如 microG Services）在容器里会
     * 抛 Resources$NotFoundException —— split 里的资源根本没进 AssetManager。
     */
    private fun buildResources(apk: File, splits: List<String> = emptyList()): Resources {
        val am = AssetManager::class.java.getDeclaredConstructor().newInstance()
        val addAssetPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
        var paths = 0
        (listOf(apk.absolutePath) + splits).forEach { path ->
            runCatching { addAssetPath.invoke(am, path) }
                .onSuccess { paths += 1 }
                .onFailure { steps += "资源跳过 " + path + "：" + it.javaClass.simpleName }
        }
        val resources = Resources(am, host.resources.displayMetrics, host.resources.configuration)
        steps += "资源加载：$paths 个 APK"
        return resources
    }'''


def main():
    s = open(P, encoding="utf-8").read()
    if "资源加载：" in s:
        print("already patched")
        return
    if OLD not in s:
        print("anchor missing")
        return
    s = s.replace(OLD, NEW, 1)
    # 调用处：buildResources(apk) -> buildResources(apk, app.splits)
    s = s.replace("buildResources(apk)", "buildResources(apk, app.splits)", 1)
    open(P, "w", encoding="utf-8", newline="\n").write(s)
    print("resources: base + splits")


if __name__ == "__main__":
    main()
