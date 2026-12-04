package com.tony.opengbox.core

import com.tony.opengbox.core.engine.systemservice.SystemServiceHooks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 系统服务 Hook 登记表（R8）。
 *
 * 它不产生运行时行为，但它是"结构对齐"的**验收凭证**：
 * GBox `p000` 里出现的服务名，在这里必须条条有记录、状态明确。
 */
class SystemServiceHooksTest {

    @Test
    fun `登记了 GBox p000 里出现的全部服务名`() {
        val services = SystemServiceHooks.ENTRIES.map { it.service }.toSet()
        // 证据来源：com/vlite/sdk/p000/*.java 里直接出现的服务名
        listOf("activity", "package", "user", "location", "notification", "telephony").forEach {
            assertTrue("缺少 $it", it in services)
        }
    }

    @Test
    fun `已实现项必须指明归属类`() {
        SystemServiceHooks.implemented().forEach { entry ->
            assertTrue("${entry.service} 缺少归属", entry.owner.startsWith("engine."))
        }
    }

    @Test
    fun `未实现项归属为占位符`() {
        SystemServiceHooks.missing().forEach { assertEquals("-", it.owner) }
    }

    @Test
    fun `覆盖率统计与条目一致`() {
        val (done, total) = SystemServiceHooks.coverage()
        assertEquals(SystemServiceHooks.ENTRIES.size, total)
        assertEquals(SystemServiceHooks.implemented().size, done)
        assertTrue(done <= total)
        // R8 时点：activity + notification 已实现
        assertEquals(2, done)
    }

    @Test
    fun `摘要包含全部服务名`() {
        val summary = SystemServiceHooks.summary()
        SystemServiceHooks.ENTRIES.forEach { assertTrue(summary.contains(it.service)) }
    }
}
