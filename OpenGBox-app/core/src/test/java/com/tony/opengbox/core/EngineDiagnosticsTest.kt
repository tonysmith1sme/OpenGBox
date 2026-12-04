package com.tony.opengbox.core

import com.tony.opengbox.core.engine.utils.EngineDiagnostics
import com.tony.opengbox.core.engine.utils.EngineDiagnostics.Sections
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 诊断快照（R19）。它本身不修 bug，但**上机时排第一线的工具**：
 * 状态是否真的挂上、服务是否真的在跑，全看这段文本。
 */
class EngineDiagnosticsTest {

    @Test
    fun `完整快照包含各段`() {
        val text = EngineDiagnostics.snapshot(
            Sections(
                hookCoverage = "系统服务 Hook：6/6",
                observeTargets = listOf("package", "user", "location"),
                installedTargets = listOf("package", "location"),
                failedTargets = listOf("user"),
                serviceStates = listOf("com.a/Svc BOUND conn=1", "com.b/Svc STARTED"),
                codeHistogram = "package: 共10次（c3×10）",
                activityThreadHosting = true,
            ),
        )
        assertTrue(text.contains("[Hook] 系统服务 Hook：6/6"))
        assertTrue(text.contains("package✓"))
        assertTrue(text.contains("user✗"))
        assertTrue(text.contains("[观察层失败] user"))
        assertTrue(text.contains("[guest 服务] 2 个"))
        assertTrue(text.contains("[transaction]"))
        assertTrue(text.contains("已接管 newActivity"))
    }

    @Test
    fun `空段不产生空壳行`() {
        val text = EngineDiagnostics.snapshot(Sections())
        assertFalse(text.contains("[Hook]"))
        assertFalse(text.contains("[观察层"))
        assertFalse(text.contains("[guest 服务]"))
        assertFalse(text.contains("[transaction]"))
        assertTrue(text.contains("未开启"))
    }

    @Test
    fun `服务列表超过八个会折叠`() {
        val many = (1..11).map { "svc$it" }
        val text = EngineDiagnostics.snapshot(Sections(serviceStates = many))
        assertTrue(text.contains("…（另有 3 个）"))
    }

    @Test
    fun `一行摘要反映托管开关`() {
        val off = EngineDiagnostics.brief(Sections(observeTargets = listOf("a", "b"), installedTargets = listOf("a")))
        assertTrue(off.contains("观察层=1/2"))
        assertTrue(off.contains("托管=off"))

        val on = EngineDiagnostics.brief(Sections(activityThreadHosting = true))
        assertTrue(on.contains("托管=on"))
    }
}
