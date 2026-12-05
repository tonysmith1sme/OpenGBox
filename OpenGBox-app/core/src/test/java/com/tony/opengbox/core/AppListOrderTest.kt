package com.tony.opengbox.core

import com.tony.opengbox.core.engine.model.AppListOrder
import com.tony.opengbox.core.engine.model.InstalledApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页列表排列：**不隐藏**任何已登记应用，只把内置的排后面并打标记。
 *
 * 这条规则来自一次真实事故：用户导入 Play Store，提示"已添加"、再导入也提示"覆盖安装"，
 * 列表却一直是空的 —— 首页当时拿 `PresetCatalog.ALL`（预设目录全集，含
 * `com.android.vending`）当黑名单过滤掉了。
 */
class AppListOrderTest {

    private fun app(pkg: String, label: String = pkg, instance: Int = 1) = InstalledApp(
        packageName = pkg,
        label = label,
        versionName = "1.0",
        versionCode = 1,
        userId = 0,
        virtualUid = 10000,
        slot = 1,
        abi = "arm64-v8a",
        minSdk = 26,
        targetSdk = 28,
        installedAt = 0L,
        apkPath = "/data/app/$pkg/base.apk",
        iconPath = null,
        launchComponent = null,
        signatures = emptyList(),
        sizeBytes = 0L,
        instanceId = instance,
    )

    @Test
    fun `预设包名不会被过滤掉（用户自己导入的 Play Store 必须可见）`() {
        val apps = listOf(app("com.android.vending", "Google Play Store"), app("com.foo.app"))
        val arranged = AppListOrder.arrange(apps, bundledPackages = emptySet())
        assertEquals(2, arranged.size)
        assertEquals("com.android.vending", arranged[0].app.packageName)
        assertTrue(arranged.none { it.bundled })
    }

    @Test
    fun `内置组件排在后面并打标记`() {
        val apps = listOf(
            app("com.google.android.gms", "microG"),
            app("com.android.vending", "Google Play Store"),
        )
        val arranged = AppListOrder.arrange(apps, bundledPackages = setOf("com.google.android.gms"))
        assertEquals("com.android.vending", arranged[0].app.packageName)
        assertFalse(arranged[0].bundled)
        assertEquals("com.google.android.gms", arranged[1].app.packageName)
        assertTrue(arranged[1].bundled)
    }

    @Test
    fun `多开实例各自参与排列`() {
        val apps = listOf(app("com.foo.app", instance = 2), app("com.google.android.gms"))
        val arranged = AppListOrder.arrange(apps, setOf("com.google.android.gms"))
        assertEquals("com.foo.app#2", arranged[0].app.instanceKey)
        assertEquals("com.google.android.gms", arranged[1].app.packageName)
    }

    @Test
    fun `空列表不炸`() {
        assertTrue(AppListOrder.arrange(emptyList(), emptySet()).isEmpty())
    }
}
