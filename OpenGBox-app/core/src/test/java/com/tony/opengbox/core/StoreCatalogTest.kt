package com.tony.opengbox.core

import com.tony.opengbox.core.store.FileKind
import com.tony.opengbox.core.store.StoreCatalog
import com.tony.opengbox.core.store.StorePlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 商店管线的纯逻辑单测：目录解析 + 下载计划。
 *
 * 这里错了的后果很具体：split 命名错 → 装完应用起来就崩（缺资源/缺类）；
 * OBB 目标名错 → 大游戏黑屏；BASE 缺失没拦住 → 下一个下载空转。
 */
class StoreCatalogTest {

    private val json = """
        {
          "schema": 1,
          "releaseTag": "t1",
          "apps": [
            {
              "id": "demo",
              "packageName": "com.example.demo",
              "label": "演示应用",
              "versionName": "1.2.3",
              "versionCode": 123,
              "description": "带 split 与 OBB 的示例",
              "files": [
                {"url": "https://cdn.example.com/demo/base.apk", "kind": "BASE", "sha256": "AA11", "size": 1000},
                {"url": "https://cdn.example.com/demo/split_config.arm64_v8a.apk", "kind": "SPLIT", "size": 200},
                {"url": "https://cdn.example.com/demo/split_config.zh.apk", "kind": "SPLIT", "size": 100},
                {"url": "https://cdn.example.com/demo/main.123.com.example.demo.obb?token=x", "kind": "OBB", "size": 5000}
              ]
            },
            {
              "id": "broken",
              "packageName": "com.example.broken",
              "files": [
                {"url": "https://cdn.example.com/broken/split.apk", "kind": "SPLIT"}
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `解析目录并丢弃没有 BASE 的条目`() {
        val catalog = StoreCatalog.parse(json)
        assertEquals("t1", catalog.releaseTag)
        assertEquals(1, catalog.apps.size)
        val app = catalog.apps.single()
        assertEquals("com.example.demo", app.packageName)
        assertEquals(123L, app.versionCode)
        assertEquals(4, app.files.size)
        assertEquals(6300L, app.totalBytes)
        // sha256 统一小写
        assertEquals("aa11", app.baseFile?.sha256)
    }

    @Test
    fun `下载计划 split 编号且 OBB 进子目录`() {
        val app = StoreCatalog.parse(json).apps.single()
        val plan = StorePlanner.plan(app)

        assertEquals(4, plan.size)
        assertEquals("base.apk", plan[0].targetName)
        assertEquals(FileKind.BASE, plan[0].kind)
        assertEquals("split-0.apk", plan[1].targetName)
        assertEquals("split-1.apk", plan[2].targetName)
        // OBB 文件名来自 URL，且去掉 query
        assertEquals("obb/main.123.com.example.demo.obb", plan[3].targetName)
        assertEquals(FileKind.OBB, plan[3].kind)
    }

    @Test
    fun `URL 文件名解析去掉 query 与 fragment`() {
        assertEquals("a.apk", StorePlanner.fileNameOf("https://x/y/a.apk?k=1#z"))
        assertEquals("download.bin", StorePlanner.fileNameOf("https://x/y/"))
    }

    @Test
    fun `空目录与坏目录不崩`() {
        assertTrue(StoreCatalog.parse("""{"apps":[]}""").apps.isEmpty())
        assertTrue(StoreCatalog.parse("""{}""").apps.isEmpty())
        // 条目缺包名 → 丢弃
        assertTrue(StoreCatalog.parse("""{"apps":[{"label":"x"}]}""").apps.isEmpty())
    }

    @Test
    fun `kind 缺省视为 BASE`() {
        assertEquals(FileKind.BASE, FileKind.from(null))
        assertEquals(FileKind.BASE, FileKind.from(""))
        assertEquals(FileKind.SPLIT, FileKind.from("split"))
        assertEquals(FileKind.OBB, FileKind.from("OBB"))
    }

    @Test
    fun `没有 files 的条目被丢弃`() {
        val parsed = StoreCatalog.parse("""{"apps":[{"packageName":"com.a"}]}""")
        assertTrue(parsed.apps.isEmpty())
    }

    @Test
    fun `baseFile 只在 BASE 存在时非空`() {
        val parsed = StoreCatalog.parse(
            """{"apps":[{"packageName":"com.a","files":[{"url":"https://x/a.apk"}]}]}""",
        )
        val app = parsed.apps.single()
        assertEquals("https://x/a.apk", app.baseFile?.url)
        assertNull(StoreCatalog.parse("""{"apps":[]}""").apps.firstOrNull()?.baseFile)
    }
}
