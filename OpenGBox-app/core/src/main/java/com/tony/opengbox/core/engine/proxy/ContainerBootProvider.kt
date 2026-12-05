package com.tony.opengbox.core.engine.proxy

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.logger.Logger
import java.io.File

/**
 * 进程启动引导（对应 GBox 由 SDK 内部 Provider 自动初始化的方式）。
 *
 * 职责：
 * 1. 进程一起来就安装**零语义风险**的系统服务观察层（package/user/location/telephony）；
 * 2. 把 [Logger] 的输出**同时写入文件**（`files/diag/engine.log`）。
 *
 * 第 2 条是真机验证逼出来的：HarmonyOS 的 logcat 主缓冲很小，guest 一启动就被自己的
 * 日志冲掉，导致容器诊断日志完全抓不到（实测 10787 行里 0 命中）。写文件后
 * `adb shell run-as com.tony.opengbox cat files/diag/engine.log` 就能拿到完整时间线。
 */
class ContainerBootProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        val ctx = context ?: return true

        installFileSink(ctx)
        // 崩溃记录要在任何 guest 代码跑起来之前就绪（进程级、多进程各写各的文件）
        runCatching { com.tony.opengbox.core.diagnostics.CrashReporter.init(ctx) }

        runCatching {
            val engine = ContainerEngine.get(ctx)
            val result = engine.installObserveTaps()
            Logger.i("boot: ${result.note}")
        }.onFailure {
            Logger.w("boot provider 初始化失败：${it.javaClass.simpleName}: ${it.message}")
        }
        return true
    }

    /** 日志落盘：logcat 会被冲掉，文件不会。 */
    private fun installFileSink(ctx: android.content.Context) {
        runCatching {
            val dir = File(ctx.filesDir, "diag").apply { mkdirs() }
            val file = File(dir, "engine.log")
            // 单文件超过 512KB 就轮转一次，避免无限增长
            if (file.exists() && file.length() > 512 * 1024) {
                file.renameTo(File(dir, "engine.log.1"))
            }
            Logger.sink = { level, message, throwable ->
                val line = buildString {
                    append(System.currentTimeMillis())
                    append(' ')
                    append(level.name.first())
                    append(' ')
                    append(message)
                    if (throwable != null) {
                        append(" | ")
                        append(throwable.javaClass.simpleName)
                        append(": ")
                        append(throwable.message)
                    }
                    append('\n')
                }
                synchronized(LOCK) {
                    file.appendText(line)
                }
            }
        }.onFailure {
            android.util.Log.w("OpenGBoxTrace", "日志落盘不可用：${it.message}")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private companion object {
        val LOCK = Any()
    }
}
