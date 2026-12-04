package com.tony.opengbox.core

import com.tony.opengbox.core.engine.systemservice.BadgeTargets
import com.tony.opengbox.core.engine.jni.GuestPathRules
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.tony.opengbox.core.engine.jni.*
import com.tony.opengbox.core.engine.proxy.*
import com.tony.opengbox.core.engine.systemservice.*

/**
 * native 规则（按包名分组）与多开安全的进程分配、角标目标表。
 *
 * 这三块错了的表现都很隐蔽：
 * - 规则串包 → A 应用读到 B 应用的数据（最严重）；
 * - 进程撞车 → 同包名两实例写同一份目录；
 * - 角标广播包名/类名写错 → 桌面数字永远不动。
 */
class RuntimeRulesTest {

    // ---------------------------------------------------------------- native 规则

    @Test
    fun `内部存储覆盖多用户前缀`() {
        val rules = GuestPathRules.rules(
            packageName = "com.foo",
            guestDataDir = "/data/data/com.foo",
            guestExternalDir = "",
            hostDataDir = "/host/data/com.foo",
            hostExternalDir = "",
        )
        val guests = rules.map { it.guest }
        // /data/data、/data/user/N、/data/user_de/N 指向同一份数据
        assertTrue(guests.contains("/data/data/com.foo"))
        GuestPathRules.USER_IDS.forEach { uid ->
            assertTrue("缺 /data/user/$uid", guests.contains("/data/user/$uid/com.foo"))
            assertTrue("缺 /data/user_de/$uid", guests.contains("/data/user_de/$uid/com.foo"))
        }
        assertTrue(rules.all { it.host == "/host/data/com.foo" })
    }

    @Test
    fun `外部存储覆盖 data obb media 与 sdcard 别名`() {
        val rules = GuestPathRules.rules(
            packageName = "com.foo",
            guestDataDir = "",
            guestExternalDir = "/storage/emulated/0/Android/data/com.foo",
            hostDataDir = "",
            hostExternalDir = "/host/ext",
        )
        val map = rules.associate { it.guest to it.host }
        // Android/data|obb|media 三处都要（SDK 30 起 media 也算）
        assertEquals("/host/ext", map["/storage/emulated/0/Android/data/com.foo"])
        assertEquals("/host/ext/obb", map["/storage/emulated/0/Android/obb/com.foo"])
        assertEquals("/host/ext/media", map["/storage/emulated/0/Android/media/com.foo"])
        // 同一物理卷的另外两种写法：/sdcard、/storage/self/primary
        assertEquals("/host/ext", map["/sdcard/Android/data/com.foo"])
        assertEquals("/host/ext", map["/storage/self/primary/Android/data/com.foo"])
        // 多用户的外部存储根
        GuestPathRules.USER_IDS.forEach { uid ->
            assertTrue(
                "缺 /storage/emulated/$uid",
                map.containsKey("/storage/emulated/$uid/Android/data/com.foo"),
            )
        }
    }

    @Test
    fun `非标准 guest 路径不额外扩展`() {
        val rules = GuestPathRules.rules(
            packageName = "com.foo",
            guestDataDir = "/data/user/0/com.foo",
            guestExternalDir = "",
            hostDataDir = "/host/data",
            hostExternalDir = "",
        )
        // 不是 /data/data/ 开头 → 只生成一条，避免把同一 host 挂到错误的 guest 前缀
        assertEquals(1, rules.size)
    }

    @Test
    fun `空输入不产生规则`() {
        assertTrue(
            GuestPathRules.rules("com.foo", "", "", "", "").isEmpty(),
        )
    }

    // ---------------------------------------------------------------- 进程分配

    @Test
    fun `实例号 1 到 8 各占一个进程`() {
        val indices = (1..SlotProcesses.COUNT).map { SlotProcesses.indexForInstance(it) }
        assertEquals(indices.size, indices.toSet().size)
        assertEquals((1..SlotProcesses.COUNT).toList(), indices)
    }

    @Test
    fun `同一包的相邻实例一定不同进程`() {
        (1 until SlotProcesses.COUNT).forEach { instance ->
            assertTrue(
                SlotProcesses.indexForInstance(instance) != SlotProcesses.indexForInstance(instance + 1),
            )
        }
    }

    @Test
    fun `非法实例号回落到进程 1`() {
        assertEquals(1, SlotProcesses.indexForInstance(0))
        assertEquals(1, SlotProcesses.indexForInstance(-5))
    }

    // ---------------------------------------------------------------- 角标

    @Test
    fun `角标目标覆盖主流启动器`() {
        val actions = BadgeTargets.targets().map { it.action }
        assertTrue(actions.any { it.contains("huawei", ignoreCase = true) })
        assertTrue(actions.contains("android.intent.action.BADGE_COUNT_UPDATE"))
        assertTrue(actions.any { it.contains("miui", ignoreCase = true) })
        assertTrue(actions.any { it.contains("samsung", ignoreCase = true) })
    }

    @Test
    fun `角标 extras 用宿主包名而不是 guest 包名`() {
        // 广播的接收方是宿主桌面；写 guest 包名会永远不生效
        val target = BadgeTargets.targets().first()
        val extras = BadgeTargets.extras(target, "com.tony.opengbox", "com.tony.opengbox.MainActivity", 3)
        assertEquals("com.tony.opengbox", extras[target.packageKey])
        assertEquals(3, extras[target.countKey])
        target.classKey?.let { assertEquals("com.tony.opengbox.MainActivity", extras[it]) }
    }
}
