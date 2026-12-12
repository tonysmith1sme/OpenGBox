package com.tony.opengbox.core

import com.tony.opengbox.core.preset.BundledPreset
import com.tony.opengbox.core.preset.ProvisionPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "首装即就绪"的计划逻辑。
 *
 * 这段错了的后果：要么每次启动都重装 95 MB（慢 + 伤闪存），要么该装的时候不装
 * （用户装完 App 打开一看"没有 Google 服务"）。
 */
class ProvisionPlanTest {

    private fun preset(
        pkg: String,
        versionCode: Long,
        required: Boolean,
    ) = BundledPreset(
        id = pkg,
        packageName = pkg,
        displayName = pkg,
        description = "",
        fileName = "$pkg.apk",
        versionName = versionCode.toString(),
        versionCode = versionCode,
        sha256 = "0".repeat(64),
        size = 1000,
        required = required,
    )

    private val gms = preset("com.google.android.gms", 252_432_036, required = true)
    private val vending = preset("com.android.vending", 84_022_636, required = false)
    private val bundled = listOf(vending, gms) // 故意把可选的放前面

    @Test
    fun `空容器时全部都要装且必需项优先`() {
        val plan = ProvisionPlan.plan(bundled, emptyMap())
        assertEquals(listOf(gms, vending), plan)
        assertTrue(plan.first().required)
    }

    @Test
    fun `已装同版本时不需要动`() {
        val installed = mapOf(
            "com.google.android.gms" to gms.versionCode,
            "com.android.vending" to vending.versionCode,
        )
        assertTrue(ProvisionPlan.plan(bundled, installed).isEmpty())
    }

    @Test
    fun `已装更高版本时不降级`() {
        val installed = mapOf("com.google.android.gms" to gms.versionCode + 1)
        val plan = ProvisionPlan.plan(listOf(gms), installed)
        assertTrue(plan.isEmpty())
    }

    @Test
    fun `已有应用即使版本更低也不被内置包覆盖`() {
        val installed = mapOf("com.google.android.gms" to gms.versionCode - 1)
        val plan = ProvisionPlan.plan(bundled, installed)
        assertEquals(listOf(vending), plan)
    }

    @Test
    fun `Play40不被同包名microG伴侣覆盖`() {
        assertTrue(ProvisionPlan.plan(listOf(vending), mapOf("com.android.vending" to 84_001_300L)).isEmpty())
    }

    @Test
    fun `只缺一个时只装那一个`() {
        val installed = mapOf("com.google.android.gms" to gms.versionCode)
        val plan = ProvisionPlan.plan(bundled, installed)
        assertEquals(listOf(vending), plan)
    }

    @Test
    fun `没有内置包时计划为空`() {
        assertTrue(ProvisionPlan.plan(emptyList(), emptyMap()).isEmpty())
    }
}
