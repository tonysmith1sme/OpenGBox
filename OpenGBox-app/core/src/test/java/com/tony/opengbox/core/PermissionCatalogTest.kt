package com.tony.opengbox.core

import com.tony.opengbox.core.onboarding.PermissionCatalog
import com.tony.opengbox.core.onboarding.PermissionItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 引导流程的权限清单（纯逻辑部分）。
 *
 * 验收点：条目随系统版本裁剪、运行时/特殊权限分得清、id 唯一。
 * 授予状态的判定依赖系统（Context），不在这里测。
 */
class PermissionCatalogTest {

    @Test
    fun `API 26 到 32 会列出读取存储`() {
        listOf(26, 28, 30, 32).forEach { sdk ->
            val ids = PermissionCatalog.items(sdk).map { it.id }
            assertTrue("sdk=$sdk 应包含存储权限：$ids", PermissionCatalog.ID_STORAGE in ids)
        }
    }

    @Test
    fun `API 33 起不再列读取存储`() {
        listOf(33, 34, 35, 37).forEach { sdk ->
            val ids = PermissionCatalog.items(sdk).map { it.id }
            assertFalse("sdk=$sdk 不该再要求存储权限：$ids", PermissionCatalog.ID_STORAGE in ids)
        }
    }

    @Test
    fun `特殊权限永远在清单里`() {
        listOf(26, 35).forEach { sdk ->
            val kinds = PermissionCatalog.items(sdk).map { it.kind }.toSet()
            assertTrue(kinds.contains(PermissionItem.Kind.OVERLAY))
            assertTrue(kinds.contains(PermissionItem.Kind.INSTALL_PACKAGES))
            assertTrue(kinds.contains(PermissionItem.Kind.ACCESSIBILITY))
        }
    }

    @Test
    fun `运行时权限串只来自运行时条目`() {
        val items = PermissionCatalog.items(30)
        val runtime = PermissionCatalog.runtimePermissions(items)
        assertTrue(runtime.contains("android.permission.GET_ACCOUNTS"))
        assertTrue(runtime.contains("android.permission.READ_EXTERNAL_STORAGE"))
        // 特殊权限不能出现在弹窗申请列表里，否则系统会静默拒绝
        assertFalse(runtime.any { it == "android.permission.SYSTEM_ALERT_WINDOW" })
        assertEquals(runtime.size, runtime.distinct().size)
    }

    @Test
    fun `条目 id 唯一且都有非空说明`() {
        val items = PermissionCatalog.items(30)
        assertEquals(items.size, items.map { it.id }.toSet().size)
        items.forEach {
            assertTrue("${it.id} 缺少标题", it.title.isNotBlank())
            assertTrue("${it.id} 缺少原因说明", it.reason.isNotBlank())
        }
    }
}
