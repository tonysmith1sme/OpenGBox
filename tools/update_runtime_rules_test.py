import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\test\java\com\tony\opengbox\core\RuntimeRulesTest.kt'
s = io.open(P, encoding='utf-8').read()

old1 = '''    @Test
    fun `内部存储生成三条前缀`() {
        val rules = GuestPathRules.rules(
            packageName = "com.foo",
            guestDataDir = "/data/data/com.foo",
            guestExternalDir = "",
            hostDataDir = "/host/data/com.foo",
            hostExternalDir = "",
        )
        assertEquals(3, rules.size)
        assertEquals("/data/data/com.foo", rules[0].guest)
        assertEquals("/data/user/0/com.foo", rules[1].guest)
        assertEquals("/data/user_de/0/com.foo", rules[2].guest)
        assertTrue(rules.all { it.host == "/host/data/com.foo" })
    }'''

new1 = '''    @Test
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
    }'''

assert old1 in s, '内部存储测试未找到'
s = s.replace(old1, new1, 1)

old2 = '''    @Test
    fun `外部存储生成 data obb media 三条`() {
        val rules = GuestPathRules.rules(
            packageName = "com.foo",
            guestDataDir = "",
            guestExternalDir = "/storage/emulated/0/Android/data/com.foo",
            hostDataDir = "",
            hostExternalDir = "/host/ext",
        )
        assertEquals(3, rules.size)
        assertEquals("/storage/emulated/0/Android/data/com.foo", rules[0].guest)
        assertEquals("/host/ext", rules[0].host)
        assertEquals("/storage/emulated/0/Android/obb/com.foo", rules[1].guest)
        assertEquals("/host/ext/obb", rules[1].host)
        assertEquals("/storage/emulated/0/Android/media/com.foo", rules[2].guest)
        assertEquals("/host/ext/media", rules[2].host)
    }'''

new2 = '''    @Test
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
    }'''

assert old2 in s, '外部存储测试未找到'
s = s.replace(old2, new2, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('RuntimeRulesTest 已更新为覆盖式断言')
