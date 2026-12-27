package com.tony.opengbox.core.diagnostics

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * 一条崩溃记录（落盘为 JSONL，一行一条）。
 *
 * 只留"能定位 + 能聚类"的最小集合：异常类、消息前 200 字、前 3 个栈帧、进程名、阶段。
 * 不记录用户数据（Intent extras、界面文本都不进）。
 */
data class CrashRecord(
    val timestamp: Long,
    val process: String,
    val phase: String,
    val exceptionClass: String,
    val message: String,
    val frames: List<String>,
    val packageName: String? = null,
) {
    /**
     * 聚类签名：异常类 + 前两帧。
     *
     * 为什么不用整条栈：同一个 bug 在不同路径下栈会差几层，但"类 + 出事的那两个方法"
     * 基本稳定；用整条栈会让 TopN 被同一问题的不同变体稀释。
     */
    val signature: String
        get() {
            val raw = exceptionClass + "|" + frames.take(2).joinToString("|")
            return runCatching {
                MessageDigest.getInstance("MD5").digest(raw.toByteArray())
                    .joinToString("") { "%02x".format(it) }.take(12)
            }.getOrDefault(raw.hashCode().toString())
        }
}

/** 一组同签名的崩溃。 */
data class CrashCluster(
    val signature: String,
    val count: Int,
    val lastSeen: Long,
    val exceptionClass: String,
    val message: String,
    val frames: List<String>,
    val process: String,
)

/**
 * 崩溃记录的存储与聚类（纯文件 + 纯函数，可 JVM 单测）。
 *
 * 为什么自建而不是接 xCrash：容器里的"崩溃"绝大多数是**被我们容忍掉的**
 * （Toast 窗口校验、guest 反射失败…），进程根本没死，xCrash 的 native 崩溃捕获
 * 看不到这些。这里记录的是"异常事件"，和 native 崩溃是互补的两层。
 */
class CrashStore(
    private val file: File,
    /** 保留的最大行数；超出后先压缩，避免无限增长。 */
    private val maxLines: Int = 500,
) {

    @Synchronized
    fun record(record: CrashRecord) {
        runCatching {
            file.parentFile?.mkdirs()
            file.appendText(encode(record).toString() + "\n")
            trimIfNeeded()
        }
    }

    /** 从异常直接记录（栈帧只取前 3 个，且只取 `类#方法`）。 */
    @Synchronized
    fun record(
        error: Throwable,
        process: String,
        phase: String,
        packageName: String? = null,
    ): CrashRecord {
        val record = CrashRecord(
            timestamp = System.currentTimeMillis(),
            process = process,
            phase = phase,
            exceptionClass = error.javaClass.name,
            // Guest exception text can contain the original Intent URI or account data.
            message = when (phase) {
                CrashReporter.ACTIVITY_LAUNCH, CrashReporter.FATAL, "tolerated" -> ""
                else -> error.message.orEmpty().take(200)
            },
            frames = error.stackTrace.take(3).map {
                it.className.substringAfterLast('.') + "#" + it.methodName
            },
            packageName = packageName,
        )
        record(record)
        return record
    }

    @Synchronized
    fun all(): List<CrashRecord> {
        if (!file.exists()) return emptyList()
        return runCatching {
            file.readLines().mapNotNull { decode(it) }
        }.getOrDefault(emptyList())
    }

    /** 按签名聚类，按"次数降序、最近发生降序"排序。 */
    @Synchronized
    fun clusters(limit: Int = 10): List<CrashCluster> = clustersFrom(all(), limit)

    /** 纯聚类（供多进程合并后的记录直接使用，不碰文件）。 */
    fun clustersFrom(records: List<CrashRecord>, limit: Int = 10): List<CrashCluster> =
        records
            .groupBy { it.signature }
            .map { (signature, list) ->
                val latest = list.maxByOrNull { it.timestamp }!!
                CrashCluster(
                    signature = signature,
                    count = list.size,
                    lastSeen = latest.timestamp,
                    exceptionClass = latest.exceptionClass,
                    message = latest.message,
                    frames = latest.frames,
                    process = latest.process,
                )
            }
            .sortedWith(compareByDescending<CrashCluster> { it.count }.thenByDescending { it.lastSeen })
            .take(limit)

    @Synchronized
    fun total(): Int = all().size

    @Synchronized
    fun clear() {
        runCatching { file.delete() }
    }

    // ---------------------------------------------------------------- 序列化

    private fun encode(record: CrashRecord): JSONObject = JSONObject().apply {
        put("t", record.timestamp)
        put("p", record.process)
        put("ph", record.phase)
        put("c", record.exceptionClass)
        put("m", record.message)
        put("f", JSONArray(record.frames))
        record.packageName?.let { put("pkg", it) }
    }

    private fun decode(line: String): CrashRecord? {
        if (line.isBlank()) return null
        return runCatching {
            val o = JSONObject(line)
            val frames = o.optJSONArray("f")
            CrashRecord(
                timestamp = o.optLong("t"),
                process = o.optString("p"),
                phase = o.optString("ph"),
                exceptionClass = o.optString("c"),
                message = o.optString("m"),
                frames = buildList {
                    if (frames != null) for (i in 0 until frames.length()) add(frames.optString(i))
                },
                packageName = o.optString("pkg").takeIf { it.isNotBlank() },
            )
        }.getOrNull()
    }

    private fun trimIfNeeded() {
        if (!file.exists()) return
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        if (lines.size <= maxLines) return
        runCatching {
            file.writeText(lines.takeLast(maxLines).joinToString("\n", postfix = "\n"))
        }
    }
}
