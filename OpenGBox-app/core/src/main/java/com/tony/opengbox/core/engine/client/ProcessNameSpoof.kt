package com.tony.opengbox.core.engine.client

import android.app.Application
import android.os.Process
import com.tony.opengbox.core.engine.reflect.HiddenApi

/**
 * 把「当前进程名」伪装成 guest 的包名。
 *
 * 为什么必须做：Play Store 在 `Application.onCreate` 里校验
 * `Application.getProcessName()` 是否出现在**它自己 manifest** 的 `<process>` 里。
 * 容器里进程名是 `com.tony.opengbox:gN`，于是它立刻抛
 * `This process name does not exist in manifest!`，后续配置加载失败、应用起不来
 * （真机日志：`Finsky: [2] aitu.b(16): This process name does not exist in manifest!`）。
 *
 * 三条路一起打，缺一条都可能在某些 ROM / API 上失效：
 * 1. `Process.setArgV0(name)` —— 改 OS 层 argv0（`/proc/self/cmdline` 跟着变）；
 * 2. `ActivityThread.mBoundApplication.processName` —— `Application.getProcessName()`
 *    的实际来源（`AppBindData.processName`，bind 时由 AMS 写入）；
 * 3. 静态 `ActivityThread.mCurrentProcessName` —— 老版本与部分 ROM 的兜底。
 */
object ProcessNameSpoof {

    /** @return 伪装后 `Application.getProcessName()` 实际返回值（便于日志核对） */
    fun apply(guestPackage: String): String {
        // Process.setArgV0 不在公开 SDK 里（@UnsupportedAppUsage），只能反射
        runCatching {
            val m = Process::class.java.getDeclaredMethod("setArgV0", String::class.java)
            m.isAccessible = true
            m.invoke(null, guestPackage)
        }

        // GBox context.k.a also updates DdmHandleAppName, so debugger/process
        // observers see the same name as Application.getProcessName().
        runCatching {
            val ddm = Class.forName("android.ddm.DdmHandleAppName")
            val setter = ddm.declaredMethods.firstOrNull {
                it.name == "setAppName" && it.parameterTypes.contentEquals(
                    arrayOf(String::class.java, Int::class.javaPrimitiveType))
            } ?: return@runCatching
            setter.isAccessible = true
            setter.invoke(null, guestPackage, android.os.Process.myUid() / 100000)
        }
        val threadClass = runCatching { Class.forName("android.app.ActivityThread") }.getOrNull()
        if (threadClass != null) {
            // 1) AppBindData.processName
            runCatching {
                val current = threadClass.getMethod("currentActivityThread").invoke(null)
                if (current != null) {
                    val bindData = readField(current, "mBoundApplication")
                    if (bindData != null) writeField(bindData, "processName", guestPackage)
                }
            }
            // 2) 静态兜底字段
            runCatching { HiddenApi.setStaticObject(threadClass, "mCurrentProcessName", guestPackage) }
        }

        // 核对：读一次真实的 getProcessName（API 28+）
        return runCatching {
            val m = Application::class.java.getMethod("getProcessName")
            (m.invoke(null) as? String) ?: guestPackage
        }.getOrElse { guestPackage }
    }

    private fun readField(target: Any, name: String): Any? {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            val field = runCatching { type!!.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                field.isAccessible = true
                return runCatching { field.get(target) }.getOrNull()
            }
            type = type.superclass
        }
        return null
    }

    private fun writeField(target: Any, name: String, value: Any?): Boolean {
        var type: Class<*>? = target.javaClass
        while (type != null) {
            val field = runCatching { type!!.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                field.isAccessible = true
                return runCatching { field.set(target, value); true }.getOrDefault(false)
            }
            type = type.superclass
        }
        return false
    }
}
