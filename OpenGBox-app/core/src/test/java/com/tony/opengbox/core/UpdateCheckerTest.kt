package com.tony.opengbox.core

import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.store.FileKind
import com.tony.opengbox.core.store.StoreApp
import com.tony.opengbox.core.store.StoreFile
import com.tony.opengbox.core.store.UpdateChecker
import com.tony.opengbox.core.store.UpdateKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 更新检查（纯逻辑）。
 *
 * 规则错了的后果：该更新的不提示（用户永远停在旧版），或者每次打开都提示"可更新"
 * 但装完还是旧版（versionCode 比较方向写反）。
 */
class UpdateCheckerTest {

    private fun storeApp(pkg: String, code: Long) = StoreApp(
        id = pkg,
        packageName = pkg,
        label = pkg,
        versionName = code.toString(),
        versionCode = code,
        files = listOf(StoreFile(url = "https://x/$pkg.apk", kind = FileKind.BASE)),
    )

    private fun installed(pkg: String, code: Long, instanceId: Int = 1) = InstalledApp(
        packageName = pkg,
        label = pkg,
        versionName = code.toString(),
        versionCode = code,
        userId = 0,
        virtualUid = 10000,
        slot = instanceId,
        abi = "arm64-v8a",
        minSdk = 26,
        targetSdk = 28,
        installedAt = 0,
        apkPath = "/tmp/$pkg.apk",
        iconPath = null,
        launchComponent = null,
        signatures = emptyList(),
        sizeBytes = 0,
        instanceId = instanceId,
    )

    @Test
    fun `未安装算新装`() {
        val items = UpdateChecker.plan(listOf(storeApp("com.a", 10)), emptyList())
        assertEquals(UpdateKind.NEW, items.single().kind)
        assertTrue(items.single().isNew)
    }

    @Test
    fun `目录版本更高算可更新`() {
        val items = UpdateChecker.plan(listOf(storeApp("com.a", 11)), listOf(installed("com.a", 10)))
        assertEquals(UpdateKind.UPDATE, items.single().kind)
        assertTrue(items.single().hasUpdate)
        assertEquals(10L, items.single().installedVersionCode)
    }

    @Test
    fun `同版本或更旧都是最新`() {
        assertEquals(
            UpdateKind.UP_TO_DATE,
            UpdateChecker.plan(listOf(storeApp("com.a", 10)), listOf(installed("com.a", 10))).single().kind,
        )
        // 容器里比目录新（例如手动装了更新的 APK）→ 不提示"可更新"
        assertEquals(
            UpdateKind.UP_TO_DATE,
            UpdateChecker.plan(listOf(storeApp("com.a", 9)), listOf(installed("com.a", 10))).single().kind,
        )
    }

    @Test
    fun `多开以一号实例为准`() {
        val instances = listOf(installed("com.a", 10, instanceId = 1), installed("com.a", 12, instanceId = 2))
        val item = UpdateChecker.plan(listOf(storeApp("com.a", 11)), instances).single()
        // 1 号是 10 → 11 更新；2 号更高也不影响判断
        assertEquals(UpdateKind.UPDATE, item.kind)
        assertEquals(10L, item.installedVersionCode)
    }

    @Test
    fun `actionable 返回新装与可更新，不含最新`() {
        val items = UpdateChecker.plan(
            listOf(storeApp("com.a", 11), storeApp("com.b", 5), storeApp("com.c", 1)),
            listOf(installed("com.a", 10), installed("com.b", 5)),
        )
        val actionable = UpdateChecker.actionable(items)
        // com.a 可更新 + com.c 未安装；com.b 已是最新
        assertEquals(2, actionable.size)
        assertEquals(setOf("com.a", "com.c"), actionable.map { it.app.packageName }.toSet())
        assertTrue(actionable.none { it.kind == UpdateKind.UP_TO_DATE })
    }

    @Test
    fun `空目录返回空计划`() {
        assertTrue(UpdateChecker.plan(emptyList(), listOf(installed("com.a", 1))).isEmpty())
    }
}
