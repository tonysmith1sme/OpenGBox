package com.tony.opengbox.core

import com.tony.opengbox.core.engine.systemservice.SemanticPriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语义化优先级（R11）：用观察层计数 + 改写风险决定"下一个该语义化哪个服务"。
 *
 * 这段错了的后果不是崩溃，而是**做无用功**：拿风险最高的 `package` 先动刀，
 * 一旦出错所有应用都查不到包。所以用单测把排序规则钉死。
 */
class SemanticPriorityTest {

    @Test
    fun `风险表覆盖四个观察目标`() {
        listOf("package", "user", "location", "telephony").forEach {
            assertTrue("缺少 $it", it in SemanticPriority.RISK)
        }
        assertEquals(SemanticPriority.Risk.HIGH, SemanticPriority.riskOf("package"))
        assertEquals(SemanticPriority.Risk.LOW, SemanticPriority.riskOf("location"))
        // 未登记的服务按 MEDIUM 处理（保守）
        assertEquals(SemanticPriority.Risk.MEDIUM, SemanticPriority.riskOf("unknown"))
    }

    @Test
    fun `同样调用次数下风险低的排前面`() {
        val ranked = SemanticPriority.rank(
            mapOf("package" to 1000, "location" to 1000),
        )
        assertEquals(listOf("location", "package"), ranked.map { it.service })
    }

    @Test
    fun `调用次数差距足够大时高风险服务也可以排前面`() {
        val ranked = SemanticPriority.rank(
            mapOf("package" to 1_000_000, "location" to 3),
        )
        assertEquals("package", ranked.first().service)
    }

    @Test
    fun `未登记的服务不进候选`() {
        val ranked = SemanticPriority.rank(mapOf("unknown" to 999, "telephony" to 5))
        assertEquals(listOf("telephony"), ranked.map { it.service })
    }

    @Test
    fun `空数据给出明确提示`() {
        assertTrue(SemanticPriority.rank(emptyMap()).isEmpty())
        assertTrue(SemanticPriority.recommend(emptyMap()).contains("暂无观察数据"))
    }

    @Test
    fun `建议文字包含服务名与风险档位`() {
        val text = SemanticPriority.recommend(mapOf("location" to 50))
        assertTrue(text.contains("location"))
        assertTrue(text.contains("LOW"))
    }

    @Test
    fun `打分随调用数单调递增`() {
        val low = SemanticPriority.score(10, SemanticPriority.Risk.LOW)
        val high = SemanticPriority.score(100, SemanticPriority.Risk.LOW)
        assertTrue(high > low)
    }
}
