package com.tony.opengbox.core.engine.render

import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * **画面图层桥**：把 guest 树里"画面不经过 `View.draw`"的视图搬进宿主窗口。
 *
 * 两类都要搬：
 * - `SurfaceView`（含 `GLSurfaceView`）：画面由 SurfaceFlinger 合成到独立图层；
 * - `TextureView`：画面由硬件层（RenderThread）合成，软件 canvas 上画不出来。
 *
 * 更糟的是 guest 的窗口不在 WMS 里：SurfaceView 连 Surface 都建不起来
 * （`surfaceCreated` 不回调），应用会卡在"等 surface"。
 *
 * 做法（不动 guest 代码）：
 * ```
 * 1. 遍历 guest 树，找到 SurfaceView / TextureView
 * 2. 原地留一个同尺寸占位 View（guest 布局、滚动、命中测试都不变），把它们移出 guest 树
 * 3. 加到宿主的 overlay 层（与渲染视图同位置同尺寸）→ 它们重新挂到真实窗口上，
 *    Surface 正常创建、硬件层正常合成
 * 4. 之后每帧按**占位 View**的 guest 坐标 + 原始尺寸算位置
 * ```
 * 第 4 步是关键：视图一旦搬走，它自己的父链就不再指向 guest 树，位置只能跟着占位算。
 */
class SurfaceBridge(
    private val overlay: FrameLayout,
    private val renderView: View,
    private val log: (String) -> Unit = {},
) {

    /** 一条接管记录：搬出去的视图 + 它在 guest 树里的占位（位置/尺寸的来源）。 */
    private class Bridged(
        val view: View,
        var placeholder: View,
        var width: Int,
        var height: Int,
        /** 搬家瞬间记下的 guest 坐标（占位视图还没走第一次 layout 时用它兜底）。 */
        var firstRect: IxRect = IxRect.EMPTY,
    )

    private val bridged = LinkedHashMap<View, Bridged>()

    /** 上一轮设置过的矩形，避免每帧改 LayoutParams（会触发测量/重绘）。 */
    private val lastRect = HashMap<View, IxRect>()

    private var syncs = 0
    private var surfaceViews = 0
    private var textureViews = 0

    fun bridgedCount(): Int = bridged.size

    /** 诊断一行：接管了几个 SurfaceView / TextureView。 */
    fun describe(): String = "图层桥：SurfaceView $surfaceViews 个 / TextureView $textureViews 个"

    /**
     * 扫描 guest 树并同步位置。建议每 N 帧调用一次（页面切换/滚动都会改变位置）。
     *
     * @param root guest 的 decorView（渲染桥的 `guestView`）
     */
    fun sync(root: View) {
        syncs++
        val found = ArrayList<View>(2)
        collect(root, found)

        // 1) 新出现的图层视图：记录尺寸 → 占位 → 搬家
        for (target in found) {
            if (bridged.containsKey(target)) continue
            val parent = target.parent as? ViewGroup
            if (parent == null) {
                log("图层桥：${target.javaClass.simpleName} 没有父容器，跳过")
                continue
            }
            val index = parent.indexOfChild(target)
            val lp = target.layoutParams
            val w = target.width
            val h = target.height
            // 搬家前先记下它当前在 guest 树里的坐标（此时 left/top 有效），
            // 占位视图要等下一次 layout 才有位置，第一帧就靠这个兜底。
            val initialRect = rectInRoot(target, root)
            runCatching {
                parent.removeViewAt(index)
                val placeholder = View(parent.context).apply {
                    layoutParams = lp
                    minimumWidth = w
                    minimumHeight = h
                }
                parent.addView(placeholder, index, lp)
                overlay.addView(target, FrameLayout.LayoutParams(1, 1))
                bridged[target] = Bridged(target, placeholder, w, h, initialRect)
                when (target) {
                    is SurfaceView -> surfaceViews++
                    is TextureView -> textureViews++
                }
                // guest 树变了，让宿主渲染视图下一帧重新 measure/layout
                runCatching { root.requestLayout() }
                log(
                    "图层桥：已接管 ${target.javaClass.simpleName} " +
                        "（原尺寸 ${w}x$h，占位保持布局，图层移入宿主窗口）",
                )
            }.onFailure {
                log("图层桥：接管失败 ${it.javaClass.simpleName}: ${it.message}")
            }
        }

        // 2) 位置同步（跟着占位算，因为视图自己已经不在 guest 树里）
        for ((target, record) in bridged.entries.toList()) {
            if (overlay.indexOfChild(target) < 0) {
                bridged.remove(target)
                lastRect.remove(target)
                continue
            }
            position(target, record, root)
        }
    }

    /** 页面销毁时把搬出去的视图摘掉，避免图层/引用留给下一页。 */
    fun detachAll() {
        for (target in bridged.keys.toList()) {
            runCatching {
                overlay.removeView(target)
                log("图层桥：已摘除 ${target.javaClass.simpleName}")
            }
        }
        bridged.clear()
        lastRect.clear()
        surfaceViews = 0
        textureViews = 0
        runCatching { overlay.removeAllViews() }
    }

    // ---------------------------------------------------------------- 内部

    private fun collect(view: View, out: MutableList<View>) {
        when (view) {
            // TextureView 也要搬：它的画面在硬件层里，软件 canvas 画不出来
            is SurfaceView, is TextureView -> out += view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) collect(view.getChildAt(i), out)
        }
    }

    private fun position(target: View, record: Bridged, root: View) {
        // 占位视图第一次 layout 之前 left/top 还是 0，这时用搬家瞬间记下的坐标兜底
        val anchor = if (record.placeholder.width > 0 && record.placeholder.height > 0) {
            rectInRoot(record.placeholder, root).takeIf { !it.isEmpty } ?: record.firstRect
        } else {
            record.firstRect
        }
        // 占位可能被 guest 重新布局（旋转/列表滚动），尺寸同步一次
        if (record.placeholder.width > 0) {
            record.width = record.placeholder.width
            record.height = record.placeholder.height
        }
        val raw = IxRect.of(anchor.left, anchor.top, record.width, record.height)
        val mapped = SurfaceGeometry.mapToView(
            rect = raw,
            rootWidth = root.width,
            rootHeight = root.height,
            viewWidth = renderView.width,
            viewHeight = renderView.height,
        )
        if (lastRect[target] == mapped) return
        lastRect[target] = mapped

        val params = target.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(1, 1)
        if (mapped.isEmpty) {
            params.width = 1
            params.height = 1
            target.visibility = View.INVISIBLE
        } else {
            params.width = mapped.width
            params.height = mapped.height
            params.leftMargin = mapped.left
            params.topMargin = mapped.top
            target.visibility = View.VISIBLE
        }
        target.layoutParams = params
        if (syncs <= 3 || syncs % 300 == 0) {
            log("图层桥：位置 $mapped（guest ${root.width}x${root.height} → 视图 ${renderView.width}x${renderView.height}）")
        }
    }

    /** 沿父链累加 left/top（guest 视图不在真实窗口里，`getLocationInWindow` 不可用）。 */
    private fun rectInRoot(view: View, root: View): IxRect {
        var left = 0
        var top = 0
        var current: View? = view
        var guard = 0
        while (current != null && current !== root && guard < 64) {
            left += current.left
            top += current.top
            val parent = current.parent as? ViewGroup
            if (parent != null) {
                left -= parent.scrollX
                top -= parent.scrollY
            }
            current = parent
            guard++
        }
        if (current !== root) return IxRect.EMPTY
        return IxRect.of(left, top, view.width, view.height)
    }
}
