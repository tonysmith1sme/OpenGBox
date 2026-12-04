package com.tony.opengbox.core

import com.tony.opengbox.core.engine.application.LaunchClassResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.tony.opengbox.core.engine.proxy.*

/**
 * 启动类替换的纯逻辑（R3：桩 → guest Activity）。
 *
 * 这段错了的后果：要么桩不替换（启动的是空壳页），要么替换到错误的类（直接崩）。
 * 因为无法在 JVM 里构造 Intent，这里用一个最小的 Intent 替身接口来测判断逻辑的**输入输出**，
 * 真正的 Intent 读取在 [LaunchClassResolver.resolve] 里只有 `getStringExtra` 两行。
 */
class LaunchClassResolverTest {

    @Test
    fun `桩类名能被识别`() {
        assertTrue(
            LaunchClassResolver.isStub(
                "com.tony.opengbox.core.engine.proxy.ComponentProxyStubs\$Activity01",
            ),
        )
        assertTrue(
            LaunchClassResolver.isStub(
                "com.tony.opengbox.core.engine.proxy.ComponentProxyStubs\$ActivityDialog0f",
            ),
        )
        assertFalse(LaunchClassResolver.isStub("com.tony.opengbox.core.engine.proxy.ProxyActivity"))
        assertFalse(LaunchClassResolver.isStub("com.example.RealActivity"))
    }

    @Test
    fun `非桩类不替换`() {
        assertNull(LaunchClassResolver.resolve("com.example.RealActivity", null))
        assertNull(LaunchClassResolver.resolve(null, null))
        assertNull(LaunchClassResolver.resolve("", null))
    }

    @Test
    fun `常量的键名与容器其它部分一致`() {
        // ProxyActivity 用的就是这两个 extra；改一边不改另一边会静默失效
        assertEquals("opengbox.extra.package", LaunchClassResolver.EXTRA_PACKAGE)
        assertEquals("opengbox.extra.component", LaunchClassResolver.EXTRA_COMPONENT)
        assertEquals(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_PACKAGE, LaunchClassResolver.EXTRA_PACKAGE)
        assertEquals(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_COMPONENT, LaunchClassResolver.EXTRA_COMPONENT)
    }
}
