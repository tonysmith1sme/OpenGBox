package com.tony.opengbox.core

import com.tony.opengbox.core.engine.render.IxRect
import com.tony.opengbox.core.engine.render.SurfaceGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SurfaceView 桥的几何换算。
 *
 * 这部分算错的后果：视频/相机画面**位置错位**（图层盖到别的地方），
 * 而画面本身是系统合成的、看起来"有内容"，很容易被误判成应用的问题。
 */
class SurfaceGeometryTest {

    @Test
    fun `尺寸一致时原样返回`() {
        val rect = IxRect.of(100, 200, 480, 270)
        assertEquals(rect, SurfaceGeometry.mapToView(rect, 1080, 1920, 1080, 1920))
    }

    @Test
    fun `缩放时按比例映射`() {
        // guest 根 1080x1920，渲染视图只有 540x960（PiP/卡片）
        val mapped = SurfaceGeometry.mapToView(
            rect = IxRect.of(100, 200, 480, 270),
            rootWidth = 1080, rootHeight = 1920,
            viewWidth = 540, viewHeight = 960,
        )
        assertEquals(IxRect.of(50, 100, 240, 135), mapped)
    }

    @Test
    fun `超出渲染区域会被裁剪`() {
        val mapped = SurfaceGeometry.mapToView(
            rect = IxRect.of(1000, 1800, 400, 400),
            rootWidth = 1080, rootHeight = 1920,
            viewWidth = 1080, viewHeight = 1920,
        )
        assertEquals(1080, mapped.right)
        assertEquals(1920, mapped.bottom)
        assertTrue(!mapped.isEmpty)
        assertEquals(80, mapped.width)
        assertEquals(120, mapped.height)
    }

    @Test
    fun `完全在区域外时为空`() {
        val mapped = SurfaceGeometry.mapToView(
            rect = IxRect.of(2000, 3000, 100, 100),
            rootWidth = 1080, rootHeight = 1920,
            viewWidth = 1080, viewHeight = 1920,
        )
        assertTrue(mapped.isEmpty)
    }

    @Test
    fun `零尺寸输入直接返回空`() {
        assertTrue(SurfaceGeometry.mapToView(IxRect.of(0, 0, 100, 100), 0, 1920, 1080, 1920).isEmpty)
        assertTrue(SurfaceGeometry.mapToView(IxRect.of(0, 0, 0, 100), 1080, 1920, 1080, 1920).isEmpty)
        assertTrue(SurfaceGeometry.mapToView(IxRect.of(0, 0, 100, 100), 1080, 1920, 0, 0).isEmpty)
    }

    @Test
    fun `负坐标被夹到 0`() {
        val mapped = SurfaceGeometry.mapToView(
            rect = IxRect.of(-50, -80, 200, 200),
            rootWidth = 1080, rootHeight = 1920,
            viewWidth = 1080, viewHeight = 1920,
        )
        assertEquals(0, mapped.left)
        assertEquals(0, mapped.top)
        assertEquals(150, mapped.right)
        assertEquals(120, mapped.bottom)
    }

    @Test
    fun `可见区域判定与裁剪一致`() {
        val rect = IxRect.of(100, 100, 200, 200)
        assertEquals(rect, SurfaceGeometry.visiblePart(rect, 1080, 1920))
        assertTrue(SurfaceGeometry.visiblePart(IxRect.of(2000, 2000, 10, 10), 1080, 1920).isEmpty)
    }
}
