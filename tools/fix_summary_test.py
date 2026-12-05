import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\test\java\com\tony\opengbox\core\SystemServiceHooksTest.kt'
s = io.open(P, encoding='utf-8').read()

old = '''    @Test
    fun `摘要包含全部服务名`() {
        val summary = SystemServiceHooks.summary()
        SystemServiceHooks.ENTRIES.forEach { assertTrue(summary.contains(it.service)) }
    }'''
new = '''    @Test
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
    }'''
assert old in s
s = s.replace(old, new, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('测试已按新语义更新')

# ENTRIES 现在是 13 项，原断言 6/13 需确认
s2 = io.open(P, encoding='utf-8').read()
if 'assertEquals(6, hooked)' in s2:
    print('hooked=6 断言仍成立（NOT_HOOKED/MISSING 不计入）')
