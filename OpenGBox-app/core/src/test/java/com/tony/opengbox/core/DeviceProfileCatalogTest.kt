package com.tony.opengbox.core

import com.tony.opengbox.core.engine.model.DeviceProfileCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置机型模板。
 *
 * 这些字段会真的写进容器进程的 `Build.*`，所以要求：
 * 1. 条目够用（10 个主流机型）；
 * 2. 字段成套且自洽（brand/manufacturer/model/device 都有，不能出现"半套"模板）；
 * 3. id 唯一，且能按 id 取回。
 */
class DeviceProfileCatalogTest {

    @Test
    fun `至少有十个内置机型`() {
        assertTrue("当前 ${DeviceProfileCatalog.PRESETS.size} 个", DeviceProfileCatalog.PRESETS.size >= 10)
    }

    @Test
    fun `每个模板字段成套`() {
        DeviceProfileCatalog.PRESETS.forEach { p ->
            assertTrue("${p.id} 缺 brand", p.brand.isNotBlank())
            assertTrue("${p.id} 缺 manufacturer", p.manufacturer.isNotBlank())
            assertTrue("${p.id} 缺 model", p.model.isNotBlank())
            assertTrue("${p.id} 缺 device", p.device.isNotBlank())
            assertTrue("${p.id} sdkInt 不合理：${p.sdkInt}", p.sdkInt in 26..40)
            assertTrue("${p.id} release 为空", p.release.isNotBlank())
            assertTrue("${p.id} locale 格式不对：${p.locale}", p.locale.contains("-"))
            assertTrue("${p.id} timezone 为空", p.timezone.isNotBlank())
        }
    }

    @Test
    fun `id 唯一且可按 id 取回`() {
        val ids = DeviceProfileCatalog.PRESETS.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        ids.forEach { id ->
            assertNotNull("取不回 $id", DeviceProfileCatalog.byId(id))
            assertEquals(id, DeviceProfileCatalog.byId(id)!!.id)
        }
    }

    @Test
    fun `label 唯一，避免设置页里出现两个同名项`() {
        val labels = DeviceProfileCatalog.PRESETS.map { it.label }
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test
    fun `默认模板不算内置模板`() {
        val default = com.tony.opengbox.core.engine.model.DeviceProfile.default()
        assertFalse(DeviceProfileCatalog.isPreset(default))
        assertTrue(DeviceProfileCatalog.isPreset(DeviceProfileCatalog.PRESETS.first()))
    }
}
