package com.tony.opengbox.core.engine.utils.antidetect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 厂商属性伪装：选档、成套覆盖、屏蔽其它厂商 —— 保证属性集合自洽。 */
class VendorPropsTest {

    @Test
    fun `宿主厂商决定自动档位`() {
        assertEquals(VendorProfile.HUAWEI, VendorProps.detect("HUAWEI", "HUAWEI"))
        assertEquals(VendorProfile.HUAWEI, VendorProps.detect("HONOR", "HONOR"))
        assertEquals(VendorProfile.XIAOMI, VendorProps.detect("Xiaomi", "Redmi"))
        assertEquals(VendorProfile.XIAOMI, VendorProps.detect("Xiaomi", "POCO"))
        assertEquals(VendorProfile.OPPO, VendorProps.detect("OPPO", "realme"))
        assertEquals(VendorProfile.OPPO, VendorProps.detect("OnePlus", "OnePlus"))
        assertEquals(VendorProfile.VIVO, VendorProps.detect("vivo", "iQOO"))
        assertEquals(VendorProfile.NATIVE, VendorProps.detect("Google", "sdk_gphone64"))
        assertEquals(VendorProfile.NATIVE, VendorProps.detect("", ""))
    }

    @Test
    fun `原生档位屏蔽全部厂商属性`() {
        val spoof = VendorProps.resolve(VendorProfile.NATIVE)
        assertTrue(spoof.overrides.isEmpty())
        assertEquals(VendorProps.VENDOR_KEYS.size, spoof.blockedKeys.size)
        assertEquals(VendorProfile.NATIVE, spoof.effective)
    }

    @Test
    fun `伪装华为时只留华为键并要求其它厂商属性被屏蔽`() {
        val spoof = VendorProps.resolve(VendorProfile.HUAWEI)
        assertEquals(VendorProfile.HUAWEI, spoof.effective)
        assertTrue(spoof.overrides.containsKey("ro.build.version.emui"))
        // 小米/OPPO/vivo 的键必须被屏蔽，否则"三家 ROM 同时存在"
        assertTrue(spoof.blockedKeys.contains("ro.miui.ui.version.code"))
        assertTrue(spoof.blockedKeys.contains("ro.build.version.opporom"))
        assertTrue(spoof.blockedKeys.contains("ro.vivo.os.build.display.id"))
        // 本厂商的键不能被自己屏蔽
        assertFalse(spoof.blockedKeys.contains("ro.build.version.emui"))
    }

    @Test
    fun `小米档位同理`() {
        val spoof = VendorProps.resolve(VendorProfile.XIAOMI)
        assertTrue(spoof.overrides.containsKey("ro.miui.ui.version.code"))
        assertTrue(spoof.blockedKeys.contains("ro.build.version.emui"))
        assertFalse(spoof.blockedKeys.contains("ro.miui.ui.version.code"))
    }

    @Test
    fun `自动档位在无厂商特征时退回原生`() {
        val spoof = VendorProps.resolve(VendorProfile.AUTO, "unknown", "unknown")
        assertEquals(VendorProfile.NATIVE, spoof.effective)
        assertEquals(VendorProps.VENDOR_KEYS.size, spoof.blockedKeys.size)
    }

    @Test
    fun `覆盖与屏蔽不重叠`() {
        VendorProfile.entries.forEach { p ->
            val spoof = VendorProps.resolve(p)
            val overlap = spoof.overrides.keys.intersect(spoof.blockedKeys.toSet())
            assertTrue("档位 $p 存在既覆盖又屏蔽的键：$overlap", overlap.isEmpty())
        }
    }
}
