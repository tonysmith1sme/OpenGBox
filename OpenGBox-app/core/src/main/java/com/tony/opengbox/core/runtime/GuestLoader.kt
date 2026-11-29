package com.tony.opengbox.core.runtime

import android.app.Activity
import android.content.ComponentName
import dalvik.system.DexClassLoader
import dalvik.system.PathClassLoader
import java.io.File

/**
 * guest APK 的类加载器。
 *
 * 关键点（都是真机上踩出来的）：
 * 1. **parent 必须是 boot classloader**（`ClassLoader.getSystemClassLoader().parent`）。
 *    用宿主 app 的 ClassLoader 当 parent 会让 guest 里的 androidx 类与宿主冲突，
 *    表现为 `VerifyError`。
 * 2. 必须用 [DexClassLoader] 而不是 `PathClassLoader`：只有它接受
 *    `librarySearchPath`，guest 的 `System.loadLibrary()`（microG 的 native 部分依赖它）
 *    才能找到我们解出来的 `.so`。
 */
object GuestLoader {

    data class Probe(val ok: Boolean, val message: String)

    /** 创建 guest 的类加载器。 */
    fun create(
        apk: File,
        optDir: File,
        libDir: File?,
        parent: ClassLoader = ClassLoader.getSystemClassLoader().parent,
    ): ClassLoader {
        optDir.mkdirs()
        return DexClassLoader(
            apk.absolutePath,
            optDir.absolutePath,
            libDir?.absolutePath,
            parent,
        )
    }

    fun probe(apkPath: String, component: String, parent: ClassLoader): Probe {
        if (apkPath.isBlank() || !File(apkPath).isFile) {
            return Probe(false, "APK 不存在：$apkPath")
        }
        val cn = ComponentName.unflattenFromString(component)
            ?: return Probe(false, "组件名无法解析：$component")

        return runCatching {
            val apk = File(apkPath)
            val loader: ClassLoader = runCatching {
                create(apk, File(apk.parentFile, "odex-probe"), null, parent)
            }.getOrElse { PathClassLoader(apkPath, parent) }

            val clazz = loader.loadClass(cn.className)
            val isActivity = Activity::class.java.isAssignableFrom(clazz)
            Probe(
                ok = isActivity,
                message = if (isActivity) {
                    "已加载 ${cn.className}（${clazz.superclass?.name}）"
                } else {
                    "已加载 ${cn.className}，但它不是 Activity 子类"
                },
            )
        }.getOrElse { t ->
            Probe(false, "类加载失败：${t.javaClass.simpleName}: ${t.message}")
        }
    }
}
