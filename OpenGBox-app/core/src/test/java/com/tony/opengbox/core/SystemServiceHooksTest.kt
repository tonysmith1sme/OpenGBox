package com.tony.opengbox.core

import com.tony.opengbox.core.engine.systemservice.SystemServiceHooks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
    fun `系统调度与实例取消分别登记`() {
        val entry = requireNotNull(SystemServiceHooks.find("alarm"))
        assertEquals(SystemServiceHooks.Status.IMPLEMENTED, entry.status)
        assertEquals("engine.systemservice.GuestAlarmManager", entry.owner)
    }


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
    fun `观察层只剩 package 与 user`() {
        // location / telephony 已从"观察层"升级为语义实现（engine.spoof.*），
        // 因此观察层只剩真正没有语义改写的两项。
        assertEquals(
            listOf("package", "user"),
            SystemServiceHooks.observeTargets(),
        )
        SystemServiceHooks.observeOnly().forEach {
            assertTrue("${it.service} 缺少归属", it.owner.contains("SystemServiceTapInstaller"))
        }
    }

    @Test
    fun `位置与运营商伪造已接管`() {
        // 这两项是"容器里能不能正常用"的分水岭：模拟器上定位链路常不通、
        // 无 SIM 设备上 telephony 全是空值，所以它们必须是 IMPLEMENTED。
        listOf("location" to "LocationSpoofer", "telephony" to "TelephonySpoofer").forEach { (service, owner) ->
            val entry = SystemServiceHooks.find(service)
            assertNotNull("$service 应列在清单里", entry)
            assertEquals("$service 应为已实现", SystemServiceHooks.Status.IMPLEMENTED, entry!!.status)
            assertTrue("$service 的归属应指向 $owner：${entry.owner}", entry.owner.contains(owner))
        }
    }

    @Test
    fun `覆盖率统计与条目一致`() {
        val (done, total) = SystemServiceHooks.coverage()
        assertEquals("总数应等于条目数", SystemServiceHooks.ENTRIES.size, total)
        assertTrue(done <= total)

        // 不写死数字：加了新服务不需要改这条测试，只校验内部自洽
        val (impl, hooked, total2) = SystemServiceHooks.coverageBreakdown()
        assertEquals(SystemServiceHooks.implemented().size, impl)
        assertEquals(impl + SystemServiceHooks.observeOnly().size, hooked)
        assertEquals(hooked, done)
        assertEquals(total2, total)
    }

    @Test
    fun `jobscheduler 已实现`() {
        val entry = SystemServiceHooks.find("jobscheduler")
        assertNotNull("jobscheduler 应列在清单里", entry)
        assertEquals(
            "jobscheduler 由 JobSchedulerBridge 接管",
            SystemServiceHooks.Status.IMPLEMENTED,
            entry!!.status,
        )
    }

    @Test
    fun `摘要区分已接管与透传`() {
        val summary = SystemServiceHooks.summary()
        val (done, total) = SystemServiceHooks.coverage()
        // 计数用 "已接管/总数" 表达，不再罗列全部服务名
        assertTrue("摘要应含 $done/$total：$summary", summary.contains("$done/$total"))
        // 透传宿主的项必须逐个列出 —— 这些是「功能可用但不隔离」的部分，要让人看见
        SystemServiceHooks.notHooked().forEach {
            assertTrue("摘要应列出透传项 ${it.service}：$summary", summary.contains(it.service))
        }
        // 待实现的项也要点名
        SystemServiceHooks.missing().forEach {
            assertTrue("摘要应列出待实现项 ${it.service}：$summary", summary.contains(it.service))
        }
    }

    @Test
    fun `透传项不计入已接管`() {
        // NOT_HOOKED 不能被算成接管，否则覆盖率虚高
        val (impl, hooked, total) = SystemServiceHooks.coverageBreakdown()
        val notHooked = SystemServiceHooks.notHooked().size
        assertEquals(total, hooked + notHooked + SystemServiceHooks.missing().size)
        assertEquals(impl + SystemServiceHooks.observeOnly().size, hooked)
    }
}
