package com.tony.opengbox.core.runtime

import android.app.Activity
import android.content.ComponentName
import dalvik.system.PathClassLoader
import java.io.File

/**
 * guest APK 的类加载探测。
 *
 * 作用：验证"容器私有目录里的 APK 能被独立 ClassLoader 加载"，这是后续组件代理的前提。
 * 注意：这里**没有**替换 ActivityThread/Instrumentation，也没有伪造 Context，
 * 因此只能证明"能加载"，不能证明"能运行"（M2 的目标）。
 */
object GuestLoader {

    data class Probe(val ok: Boolean, val message: String)

    fun probe(apkPath: String, component: String, parent: ClassLoader): Probe {
        if (apkPath.isBlank() || !File(apkPath).isFile) {
            return Probe(false, "APK 不存在：$apkPath")
        }
        val cn = ComponentName.unflattenFromString(component)
            ?: return Probe(false, "组件名无法解析：$component")

        return runCatching {
            val loader = PathClassLoader(apkPath, parent)
            val clazz = loader.loadClass(cn.className)
            val isActivity = Activity::class.java.isAssignableFrom(clazz)
            Probe(
                ok = isActivity,
                message = if (isActivity) {
                    "已用 PathClassLoader 加载 ${cn.className}（${clazz.superclass?.name}）"
                } else {
                    "已加载 ${cn.className}，但它不是 Activity 子类"
                }
            )
        }.getOrElse { t ->
            Probe(false, "类加载失败：${t.javaClass.simpleName}: ${t.message}")
        }
    }
}
