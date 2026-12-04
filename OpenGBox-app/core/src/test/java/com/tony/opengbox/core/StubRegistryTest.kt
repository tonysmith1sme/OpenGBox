package com.tony.opengbox.core

import com.tony.opengbox.core.engine.proxy.ComponentProxyStubs
import com.tony.opengbox.core.engine.proxy.StubRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 组件桩索引（与 GBox 的 stubId / 命名规则一致）。
 *
 * GBox 的事实（来自 .analysis 反编译）：
 * - `ComponentProxyStubs`：12 族 × 100 槽 = 1200 个类，`<Family><两位十六进制槽号>`；
 * - `stubId = userId * 100000 + idx`；
 * - manifest 里 800 个 activity 元素带 `android:process=":vlapp01..64"`。
 *
 * 我们保持同一套编码，便于逐项对照。
 */
class StubRegistryTest {

    @Test
    fun `族与槽位数量与 GBox 一致`() {
        assertEquals(100, ComponentProxyStubs.SLOT_COUNT)
        assertEquals(12, ComponentProxyStubs.FAMILIES.size)
        assertEquals(8, StubRegistry.ACTIVITY_FAMILIES.size)
        assertEquals(3, StubRegistry.SERVICE_FAMILIES.size)
        // 8 activity + 3 service + 1 provider = 12
        assertEquals(12, StubRegistry.ACTIVITY_FAMILIES.size + StubRegistry.SERVICE_FAMILIES.size + 1)
    }

    @Test
    fun `槽号用两位十六进制`() {
        assertEquals("01", StubRegistry.slotName(1))
        assertEquals("0f", StubRegistry.slotName(15))
        assertEquals("10", StubRegistry.slotName(16))
        assertEquals("64", StubRegistry.slotName(100))
        // 越界收敛到边界
        assertEquals("01", StubRegistry.slotName(0))
        assertEquals("64", StubRegistry.slotName(999))
    }

    @Test
    fun `类名与 GBox 的嵌套类命名一致`() {
        assertEquals(
            "com.tony.opengbox.core.engine.proxy.ComponentProxyStubs\$Activity0f",
            StubRegistry.className("Activity", 15),
        )
        assertEquals(
            "com.tony.opengbox.core.engine.proxy.ComponentProxyStubs\$ContentProvider64",
            StubRegistry.providerClass(100),
        )
        assertEquals(
            "com.tony.opengbox.core.engine.proxy.ComponentProxyStubs\$TelecomService10",
            StubRegistry.className("TelecomService", 16),
        )
    }

    @Test
    fun `stubId 编码与 GBox 一致`() {
        // 槽位从 1 开始，编码时减一：userId=0/第 0 族/第 1 槽 → 0
        assertEquals(0, StubRegistry.stubId(0, 0, 1))
        // 第 1 族第 1 槽 → 100
        assertEquals(100, StubRegistry.stubId(0, 1, 1))
        // 第 0 族第 100 槽 → 99（不越过族边界）
        assertEquals(99, StubRegistry.stubId(0, 0, 100))
        // userId=1 起点 = 100000
        assertEquals(100_000 + 100, StubRegistry.stubId(1, 1, 1))
    }

    @Test
    fun `stubId 可逆`() {
        listOf(
            Triple(0, 0, 1),
            Triple(0, 7, 64),
            Triple(1, 11, 100),
            Triple(3, 2, 55),
        ).forEach { (user, family, slot) ->
            val id = StubRegistry.stubId(user, family, slot)
            val decoded = StubRegistry.decode(id)
            assertEquals(Triple(user, family, slot), Triple(decoded.first, decoded.second, decoded.third))
        }
    }

    @Test
    fun `槽位到进程的取模规则`() {
        assertEquals(":g1", StubRegistry.processFor(1))
        assertEquals(":g64", StubRegistry.processFor(64))
        assertEquals(":g1", StubRegistry.processFor(65))
        assertEquals(":g1", StubRegistry.processFor(0))
        // 与 GBox 的 :vlapp01..64 同一套取模
        assertEquals(":g4", StubRegistry.processFor(100, processCount = 8))
    }

    @Test
    fun `类名可反查族与槽`() {
        val parsed = StubRegistry.parseClass(
            "com.tony.opengbox.core.engine.proxy.ComponentProxyStubs\$ActivityPortrait0f",
        )
        assertEquals("ActivityPortrait" to 15, parsed)
        assertNull(StubRegistry.parseClass("com.foo.Bar"))
    }

    @Test
    fun `族名顺序稳定`() {
        // 顺序一旦变了 stubId 的含义就变了，这里锁死
        assertEquals(
            listOf(
                "Activity",
                "ActivityPortrait",
                "ActivityLandscape",
                "ActivityPIP",
                "ActivityPIPPortrait",
                "ActivityPIPLandscape",
                "ActivityDialog",
                "ActivityDialogLandscape",
                "Service",
                "ForegroundService",
                "TelecomService",
                "ContentProvider",
            ),
            ComponentProxyStubs.FAMILIES,
        )
        assertTrue(StubRegistry.familyIndexOf("ContentProvider") == 11)
    }
}
