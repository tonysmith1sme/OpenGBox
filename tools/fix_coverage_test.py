import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\test\java\com\tony\opengbox\core\SystemServiceHooksTest.kt'
s = io.open(P, encoding='utf-8').read()

start = s.find('    @Test\n    fun `覆盖率统计与条目一致`()')
assert start > 0, '未找到目标测试'
end = s.find('    @Test', start + 10)
assert end > start

new_test = '''    @Test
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

'''

s = s[:start] + new_test + s[end:]
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('测试已改为自洽断言')
