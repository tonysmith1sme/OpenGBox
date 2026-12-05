package com.tony.opengbox.core.engine.render

/** 整数矩形（不依赖 Android 类，方便 JVM 单测）。 */
data class IxRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    companion object {
        val EMPTY = IxRect(0, 0, 0, 0)
        fun of(left: Int, top: Int, width: Int, height: Int) = IxRect(left, top, left + width, top + height)
    }
}

/**
 * SurfaceView 桥接用的几何计算（纯函数）。
 *
 * 背景：guest 的视图树是我们自己 measure/layout 的，`SurfaceView` 不在 WMS 里，
 * 它的图层不会被合成 —— 视频/相机/游戏画面因此是黑的。桥接的做法是把这些
 * SurfaceView **搬进宿主窗口**（真实图层），所以必须知道"它原本应该画在哪"。
 *
 * 计算分两步：
 * 1. 沿父链把子视图的 left/top 累加，得到它在 guest 根视图坐标系里的位置；
 * 2. 根视图尺寸与渲染视图（GuestRenderView）尺寸不一致时（PiP / 对话框卡片会缩放），
 *    按比例映射并裁剪到渲染区域。
 */
object SurfaceGeometry {

    /**
     * @param rect 子视图在 guest 根坐标系里的矩形
     * @param rootWidth/rootHeight guest 根视图尺寸
     * @param viewWidth/viewHeight 渲染视图尺寸（宿主窗口里的实际尺寸）
     */
    fun mapToView(
        rect: IxRect,
        rootWidth: Int,
        rootHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
    ): IxRect {
        if (rect.isEmpty || rootWidth <= 0 || rootHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) {
            return IxRect.EMPTY
        }
        if (rootWidth == viewWidth && rootHeight == viewHeight) {
            return clamp(rect, viewWidth, viewHeight)
        }
        val sx = viewWidth.toFloat() / rootWidth
        val sy = viewHeight.toFloat() / rootHeight
        val left = (rect.left * sx).toInt()
        val top = (rect.top * sy).toInt()
        val right = (rect.right * sx).toInt()
        val bottom = (rect.bottom * sy).toInt()
        return clamp(IxRect(left, top, right, bottom), viewWidth, viewHeight)
    }

    /** 裁剪到 [0,viewWidth] × [0,viewHeight]；完全在外或尺寸为 0 时返回 EMPTY。 */
    fun clamp(rect: IxRect, viewWidth: Int, viewHeight: Int): IxRect {
        if (rect.isEmpty || viewWidth <= 0 || viewHeight <= 0) return IxRect.EMPTY
        val l = rect.left.coerceIn(0, viewWidth)
        val t = rect.top.coerceIn(0, viewHeight)
        val r = rect.right.coerceIn(0, viewWidth)
        val b = rect.bottom.coerceIn(0, viewHeight)
        return if (r <= l || b <= t) IxRect.EMPTY else IxRect(l, t, r, b)
    }

    /**
     * 两个矩形是否有可见交集（用于"SurfaceView 滚出屏幕就隐藏图层"）。
     */
    fun visiblePart(rect: IxRect, viewWidth: Int, viewHeight: Int): IxRect =
        clamp(rect, viewWidth, viewHeight)
}
