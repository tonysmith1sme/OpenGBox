package com.tony.opengbox.core

import com.tony.opengbox.core.diagnostics.CrashRecord
import com.tony.opengbox.core.diagnostics.CrashReporter
import com.tony.opengbox.core.diagnostics.CrashStore
import com.tony.opengbox.core.diagnostics.HostExitHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 崩溃记录与聚类（崩溃治理的最小闭环）。
 *
 * 关注三件事：
 * 1. 同一问题的不同栈变体要聚成一簇（否则 TopN 被稀释）；
 * 2. 不同问题不能混在一起（否则排错时被误导）；
 * 3. 文件不能无限增长（容器里容忍的异常很频繁）。
 */
class CrashStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun store(maxLines: Int = 100): Pair<CrashStore, File> {
        val file = File(temp.root, "crashes.jsonl")
        return CrashStore(file, maxLines) to file
    }

    private fun record(
        cls: String = "java.lang.IllegalStateException",
        msg: String = "boom",
        frames: List<String> = listOf("MainActivity#onCreate", "BaseActivity#start", "Helper#run"),
        process: String = ":g1",
        timestamp: Long = 1L,
    ) = CrashRecord(
        timestamp = timestamp,
        process = process,
        phase = "uncaught",
        exceptionClass = cls,
        message = msg,
        frames = frames,
    )

    @Test
    fun `记录后能读回`() {
        val (s, _) = store()
        s.record(record())
        val all = s.all()
        assertEquals(1, all.size)
        assertEquals("java.lang.IllegalStateException", all[0].exceptionClass)
        assertEquals(listOf("MainActivity#onCreate", "BaseActivity#start", "Helper#run"), all[0].frames)
        assertEquals(1, s.total())
    }

    @Test
    fun `同一问题的不同栈变体聚成一簇`() {
        val (s, _) = store()
        s.record(record(timestamp = 1))
        // 第三帧不同（同一个 bug 走了另一条路径）
        s.record(record(frames = listOf("MainActivity#onCreate", "BaseActivity#start", "Other#run"), timestamp = 2))
        val clusters = s.clusters()
        assertEquals(1, clusters.size)
        assertEquals(2, clusters[0].count)
        // 取最近一条作为样本
        assertEquals(2L, clusters[0].lastSeen)
    }

    @Test
    fun `不同异常或不同入口分属不同簇`() {
        val (s, _) = store()
        s.record(record(cls = "java.lang.IllegalStateException", timestamp = 1))
        s.record(record(cls = "java.lang.NullPointerException", timestamp = 2))
        s.record(record(frames = listOf("Settings#open", "Nav#go"), timestamp = 3))
        assertEquals(3, s.clusters().size)
    }

    @Test
    fun `按次数降序排`() {
        val (s, _) = store()
        repeat(3) { s.record(record(cls = "java.lang.NullPointerException", timestamp = it.toLong())) }
        s.record(record(cls = "java.lang.IllegalStateException", timestamp = 10))
        val clusters = s.clusters()
        assertEquals("java.lang.NullPointerException", clusters[0].exceptionClass)
        assertEquals(3, clusters[0].count)
        assertEquals(1, clusters[1].count)
    }

    @Test
    fun `超出上限时保留最近记录`() {
        val (s, file) = store(maxLines = 5)
        for (i in 0 until 8) {
            s.record(record(msg = "m$i", timestamp = i.toLong()))
        }
        val lines = file.readLines().filter { it.isNotBlank() }
        assertEquals(5, lines.size)
        // 保留的是最后 5 条
        assertTrue(lines.last().contains("m7"))
    }

    @Test
    fun `损坏的行被跳过而不是抛异常`() {
        val (s, file) = store()
        file.parentFile?.mkdirs()
        s.record(record())
        file.appendText("{ not json\n")
        assertEquals(1, s.all().size)
    }

    @Test
    fun `清空后为空`() {
        val (s, _) = store()
        s.record(record())
        s.clear()
        assertEquals(0, s.total())
        assertTrue(s.all().isEmpty())
    }

    @Test
    fun `合并多进程记录后聚类`() {
        val a = CrashStore(File(temp.root, "crashes-1.jsonl"))
        val b = CrashStore(File(temp.root, "crashes-2.jsonl"))
        a.record(record(process = ":g1", timestamp = 1))
        b.record(record(process = ":g2", timestamp = 2))
        val merged = a.all() + b.all()
        val clusters = a.clustersFrom(merged)
        assertEquals(1, clusters.size)
        assertEquals(2, clusters[0].count)
    }

    @Test
    fun `从异常记录只取前三个栈帧`() {
        val (s, _) = store()
        val error = IllegalStateException("kaboom")
        val record = s.record(error, process = ":g3", phase = "container-start")
        assertEquals("java.lang.IllegalStateException", record.exceptionClass)
        assertTrue(record.frames.size <= 3)
        assertEquals("kaboom", record.message)
    }

    @Test fun lastLaunchFailureSurvivesFrequentBackgroundErrorsAndOmitsGuestText() {
        val a = CrashStore(File(temp.root, "crashes-1.jsonl"))
        val b = CrashStore(File(temp.root, "crashes-2.jsonl"))
        repeat(4) { a.record(record(timestamp = it.toLong())) }
        a.record(record(timestamp = 5).copy(phase = CrashReporter.ACTIVITY_LAUNCH, packageName = "older"))
        val error = NullPointerException("private uri from guest")
        error.stackTrace = arrayOf(StackTraceElement("j$.time.Duration", "between", "Source", 3))
        b.record(error, ":g2", CrashReporter.ACTIVITY_LAUNCH, "com.android.vending")
        val report = CrashReporter.reportFrom(temp.root, 1)
        assertEquals(6, report.total)
        assertEquals(5, report.clusters.single().count)
        val last = requireNotNull(report.lastLaunchFailure)
        assertEquals("com.android.vending", last.packageName)
        assertEquals(listOf("Duration#between"), last.frames)
        assertEquals("", last.message)
        assertTrue(!File(temp.root, "crashes-2.jsonl").readText().contains("private uri"))
    }

    @Test fun exitSummaryDistinguishesNativeCrashesAndNeverReportsNormalStopsAsCrashes() {
        assertEquals(null, HostExitHistory.describe(android.app.ApplicationExitInfo.REASON_EXIT_SELF, 0))
        assertEquals("进程自行退出（状态码 1）", HostExitHistory.describe(android.app.ApplicationExitInfo.REASON_EXIT_SELF, 1))
        assertEquals("原生代码崩溃", HostExitHistory.describe(android.app.ApplicationExitInfo.REASON_CRASH_NATIVE, 0))
        assertEquals("进程收到信号 9", HostExitHistory.describe(android.app.ApplicationExitInfo.REASON_SIGNALED, 9))
        assertEquals(null, HostExitHistory.describe(android.app.ApplicationExitInfo.REASON_USER_REQUESTED, 0))
        assertTrue(!HostExitHistory.isOwnQuery("host", "host"))
    }

    @Test fun recentFatalIsNotDisplacedByBackgroundNoiseAndOmitsGuestInput() {
        val file = File(temp.root, "crashes-3.jsonl")
        val store = CrashStore(file)
        val error = IllegalStateException("private account and login url")
        store.record(error, ":g1", CrashReporter.FATAL)
        repeat(6) { store.record(record(timestamp = 100 + it.toLong())) }
        store.record(error, ":g1", "tolerated")
        val report = CrashReporter.reportFrom(temp.root, 1)
        assertEquals(IllegalStateException::class.java.name, report.lastFatal?.exceptionClass)
        assertEquals(null, report.lastLaunchFailure)
        assertTrue(!file.readText().contains("private account"))
    }

    @Test fun exitSummaryOnlyNamesTheHostAndItsDeclaredSlots() {
        assertEquals("主进程", HostExitHistory.processLabel("host", "host"))
        assertEquals(":g1", HostExitHistory.processLabel("host", "host:g1"))
        listOf(null, "host:g0", "host:g999", "host:g1:helper", "other:g1", "host:guest").forEach {
            assertEquals(null, HostExitHistory.processLabel("host", it))
        }
    }
}
