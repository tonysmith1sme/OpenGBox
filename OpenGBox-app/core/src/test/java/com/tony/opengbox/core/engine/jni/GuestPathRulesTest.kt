package com.tony.opengbox.core.engine.jni

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 影子文件系统规则表与伪 uid 的纯逻辑测试。 */
class GuestPathRulesTest {

    private val pkg = "com.example.app"

    private fun rules(
        userIds: IntRange = GuestPathRules.USER_IDS,
    ) = GuestPathRules.rules(
        packageName = pkg,
        guestDataDir = "/data/data/$pkg",
        guestExternalDir = "/storage/emulated/0/Android/data/$pkg",
        hostDataDir = "/host/data/$pkg",
        hostExternalDir = "/host/data/$pkg/external",
        userIds = userIds,
    ).associate { it.guest to it.host }

    @Test
    fun `私有目录三写法都指向同一份数据`() {
        val map = rules()
        assertEquals("/host/data/$pkg", map["/data/data/$pkg"])
        for (uid in GuestPathRules.USER_IDS) {
            assertEquals("/host/data/$pkg", map["/data/user/$uid/$pkg"])
            assertEquals("/host/data/$pkg", map["/data/user_de/$uid/$pkg"])
        }
    }

    @Test
    fun `外部存储三处都重定向`() {
        val map = rules()
        val hostExt = "/host/data/$pkg/external"
        assertEquals(hostExt, map["/storage/emulated/0/Android/data/$pkg"])
        assertEquals("$hostExt/obb", map["/storage/emulated/0/Android/obb/$pkg"])
        assertEquals("$hostExt/media", map["/storage/emulated/0/Android/media/$pkg"])
    }

    @Test
    fun `sdcard 与 self primary 别名也覆盖`() {
        val map = rules()
        for (root in listOf("/sdcard", "/storage/self/primary")) {
            assertTrue("缺 $root/Android/data", map.containsKey("$root/Android/data/$pkg"))
            assertTrue("缺 $root/Android/obb", map.containsKey("$root/Android/obb/$pkg"))
            assertTrue("缺 $root/Android/media", map.containsKey("$root/Android/media/$pkg"))
        }
    }

    @Test
    fun `多用户的外部存储根也覆盖`() {
        val map = rules(userIds = 0..2)
        for (uid in 0..2) {
            assertTrue(map.containsKey("/storage/emulated/$uid/Android/data/$pkg"))
        }
        // 不在范围内的用户不应出现
        assertTrue(!map.containsKey("/storage/emulated/9/Android/data/$pkg"))
    }

    @Test
    fun `规则不重复且非空`() {
        val list = GuestPathRules.rules(
            packageName = pkg,
            guestDataDir = "/data/data/$pkg",
            guestExternalDir = "/storage/emulated/0/Android/data/$pkg",
            hostDataDir = "/host/data/$pkg",
            hostExternalDir = "/host/data/$pkg/external",
        )
        assertEquals("同一 guest 前缀不应重复", list.size, list.map { it.guest }.toSet().size)
        assertTrue(list.isNotEmpty())
        assertTrue(list.all { it.host.isNotEmpty() })
    }

    @Test
    fun `空输入不产出规则`() {
        val list = GuestPathRules.rules(
            packageName = pkg,
            guestDataDir = "",
            guestExternalDir = "",
            hostDataDir = "",
            hostExternalDir = "",
        )
        assertTrue(list.isEmpty())
    }

    @Test
    fun `豁免表包含容器自身目录`() {
        val host = "com.tony.opengbox"
        val exempt = GuestPathRules.exemptions(host)
        assertTrue(exempt.contains("/proc"))
        assertTrue(exempt.contains("/data/data/$host"))
        assertTrue(exempt.contains("/storage/emulated/0/Android/data/$host"))
    }

    // ---- 伪 uid ----

    @Test
    fun `伪 uid 稳定且在真实区间内`() {
        val a = FakeUid.of(pkg, 1)
        val b = FakeUid.of(pkg, 1)
        assertEquals("同包同实例必须稳定", a, b)
        assertTrue("应在应用 uid 区间", a >= FakeUid.BASE)
    }

    @Test
    fun `不同实例拿到不同 uid`() {
        assertNotEquals(FakeUid.of(pkg, 1), FakeUid.of(pkg, 2))
    }

    @Test
    fun `与宿主 uid 相同时顺延`() {
        val natural = FakeUid.of(pkg, 1)
        val shifted = FakeUid.of(pkg, 1, hostUid = natural)
        assertNotEquals(natural, shifted)
        assertEquals(natural + 1, shifted)
    }

    @Test
    fun `包名不同则 uid 不同`() {
        assertNotEquals(FakeUid.of("com.a.one", 1), FakeUid.of("com.b.two", 1))
    }
}
