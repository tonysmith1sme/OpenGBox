package com.tony.opengbox.core.diagnostics

import android.content.Context
import java.io.File
import java.lang.ref.WeakReference

/**
 * 崩溃记录的进程级入口（宿主与各个 `:gN` 进程共用一个目录）。
 *
 * 两个特点：
 * 1. **多进程安全**：每个进程各写自己的文件（`crashes-<pid>.jsonl`），
 *    读取时合并 —— 避免多进程同时 append 同一个文件互相截断。
 * 2. **失败静默**：记录崩溃的代码本身绝不能再抛（否则崩溃处理器里再崩一次）。
 */
object CrashReporter {
    const val ACTIVITY_LAUNCH = "activity-launch"
    const val FATAL = "fatal"

    data class Page(val time: Long, val title: String, val summary: String)

    data class Report(
        val total: Int,
        val clusters: List<CrashCluster>,
        val lastLaunchFailure: CrashRecord?,
        val lastFatal: CrashRecord? = null,
        val recentPages: List<Page> = emptyList(),
    )

    @Volatile
    private var store: CrashStore? = null

    @Volatile
    private var dir: File? = null

    @Volatile
    internal var pageDir: File? = null
        private set

    fun init(context: Context) {
        if (store != null) return
        synchronized(this) {
            if (store != null) return
            val base = File(context.filesDir, "diag/crashes").apply { mkdirs() }
            dir = base
            pageDir = runCatching { File(context.noBackupFilesDir, "page-traces") }.getOrNull()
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

    // Guest 的异常处理器可能先终止进程，也可能继续交给宿主。只记录同一异常一次。
    private val lastUncaught = ThreadLocal<WeakReference<Throwable>>()

    fun recordUncaught(error: Throwable, tolerated: Boolean) {
        runCatching {
            if (lastUncaught.get()?.get() === error) return
            lastUncaught.set(WeakReference(error))
            record(error, if (tolerated) "tolerated" else FATAL)
        }
    }

    /** 单独保留最近一次启动失败，避免它被频繁发生的后台异常挤出前几名。 */
    fun report(limit: Int = 10): Report =
        reportFrom(dir, limit).copy(recentPages = PageTrace.recent(pageDir))

    fun clusters(limit: Int = 10): List<CrashCluster> = report(limit).clusters
    fun total(): Int = report(0).total

    internal fun reportFrom(base: File?, limit: Int): Report = runCatching {
        val stores = base?.listFiles { f -> f.isFile && f.name.startsWith("crashes-") }.orEmpty()
            .map { CrashStore(it) }
        val all = stores.flatMap { it.all() }
        Report(
            total = all.size,
            clusters = stores.firstOrNull()?.clustersFrom(all, limit).orEmpty(),
            lastLaunchFailure = all.filter { it.phase == ACTIVITY_LAUNCH }.maxByOrNull { it.timestamp },
            lastFatal = all.filter { it.phase == FATAL }.maxByOrNull { it.timestamp },
        )
    }.getOrDefault(Report(0, emptyList(), null))

    fun clear() {
        runCatching {
            dir?.listFiles()?.forEach { it.delete() }
            pageDir?.listFiles()?.filter { it.isFile && it.extension == "trace" }?.forEach { it.delete() }
        }
    }

    private fun currentProcessName(): String = runCatching {
        val bytes = File("/proc/self/cmdline").readBytes()
        val end = bytes.indexOf(0.toByte()).let { if (it < 0) bytes.size else it }
        String(bytes, 0, end).ifBlank { "pid-" + android.os.Process.myPid() }
    }.getOrDefault("pid-" + android.os.Process.myPid())
}
