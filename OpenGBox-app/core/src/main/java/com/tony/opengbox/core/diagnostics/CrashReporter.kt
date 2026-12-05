package com.tony.opengbox.core.diagnostics

import android.content.Context
import java.io.File

/**
 * 崩溃记录的进程级入口（宿主与各个 `:gN` 进程共用一个目录）。
 *
 * 两个特点：
 * 1. **多进程安全**：每个进程各写自己的文件（`crashes-<pid>.jsonl`），
 *    读取时合并 —— 避免多进程同时 append 同一个文件互相截断。
 * 2. **失败静默**：记录崩溃的代码本身绝不能再抛（否则崩溃处理器里再崩一次）。
 */
object CrashReporter {

    @Volatile
    private var store: CrashStore? = null

    @Volatile
    private var dir: File? = null

    fun init(context: Context) {
        if (store != null) return
        synchronized(this) {
            if (store != null) return
            val base = File(context.filesDir, "diag/crashes").apply { mkdirs() }
            dir = base
            store = CrashStore(File(base, "crashes-${android.os.Process.myPid()}.jsonl"))
        }
    }

    fun record(error: Throwable, phase: String, packageName: String? = null) {
        val s = store ?: return
        runCatching {
            s.record(
                error = error,
                process = currentProcessName(),
                phase = phase,
                packageName = packageName,
            )
        }
    }

    /** 合并所有进程的记录后聚类。 */
    fun clusters(limit: Int = 10): List<CrashCluster> = runCatching {
        val base = dir ?: return emptyList()
        val files = base.listFiles { f -> f.isFile && f.name.startsWith("crashes-") } ?: return emptyList()
        val all = files.flatMap { f -> CrashStore(f).all() }
        val merged = CrashStore(File(base, "aggregate.tmp"))
        // 复用聚类逻辑：先把合并结果写进内存（不落盘），这里直接用同一套分组
        merged.clustersFrom(all, limit)
    }.getOrDefault(emptyList())

    fun total(): Int = runCatching {
        val base = dir ?: return 0
        (base.listFiles { f: File -> f.isFile && f.name.startsWith("crashes-") } ?: emptyArray())
            .sumOf { CrashStore(it).total() }
    }.getOrDefault(0)

    fun clear() {
        runCatching {
            dir?.listFiles()?.forEach { it.delete() }
        }
    }

    private fun currentProcessName(): String = runCatching {
        val bytes = File("/proc/self/cmdline").readBytes()
        val end = bytes.indexOf(0.toByte()).let { if (it < 0) bytes.size else it }
        String(bytes, 0, end).ifBlank { "pid-" + android.os.Process.myPid() }
    }.getOrDefault("pid-" + android.os.Process.myPid())
}
