package com.tony.opengbox.core.engine.render

import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * **SurfaceView 桥**：把 guest 树里的 `SurfaceView` 搬进宿主窗口，让它重新长出真实图层。
 *
 * 为什么必须这么做：我们的绘制桥是在 `GuestRenderView.onDraw` 里调 `guest.draw(canvas)`。
 * 而 `SurfaceView` 的画面由 SurfaceFlinger 直接合成到自己的图层上，**不经过 `View.draw`**；
 * 更糟的是 guest 的窗口不在 WMS 里，SurfaceView 连 Surface 都建不起来
 * （`surfaceCreated` 不回调），视频/相机类应用会直接卡在"等 surface"。
 *
 * 做法（不动 guest 代码）：
 * ```
 * 1. 遍历 guest 树，找到 SurfaceView / GLSurfaceView（后者是 SurfaceView 子类）
 * 2. 在原位置留下同尺寸占位 View（guest 布局与触摸区域不变），把 SurfaceView 移出 guest 树
 * 3. 把 SurfaceView 加到宿主的 overlay 层（FrameLayout，位于渲染视图之上）
 * 4. 之后每帧按**占位 View**所在的 guest 坐标算出位置，映射到 overlay 并设置 LayoutParams
 * ```
 * 第 4 步是关键：SurfaceView 一旦搬走，它自己的父链就不再指向 guest 树，
 * 所以位置必须跟着**占位 View**算（占位留在原位，尺寸也留在占位身上）。
 *
 * 已知边界（都会记日志，不静默失败）：
 * - `TextureView` 不走 SurfaceView 的图层路径，这里只检测与提示，不搬运；
 * - 搬出去的 SurfaceView 不再参与 guest 的可见性计算，所以完全滚出屏幕时我们主动隐藏它。
 */
class SurfaceBridge(
    private val overlay: FrameLayout,
    private val renderView: View,
    private val log: (String) -> Unit = {},
) {

    /** 一条接管记录：搬出去的 SurfaceView + 它在 guest 树里的占位（位置/尺寸的来源）。 */
    private class Bridged(
        val surface: SurfaceView,
        var placeholder: View,
        var width: Int,
        var height: Int,
        /** 搬家瞬间记下的 guest 坐标（占位视图还没走第一次 layout 时用它兜底）。 */
        var firstRect: IxRect = IxRect.EMPTY,
    )

    private val bridged = LinkedHashMap<SurfaceView, Bridged>()

    /** 上一轮设置过的矩形，避免每帧改 LayoutParams（会触发测量/重绘）。 */
    private val lastRect = HashMap<SurfaceView, IxRect>()

    private var lastTextureCount = -1
    private var syncs = 0

    fun bridgedCount(): Int = bridged.size

    /**
     * 扫描 guest 树并同步位置。建议每 N 帧调用一次（页面切换/滚动都会改变位置）。
     *
     * @param root guest 的 decorView（渲染桥的 `guestView`）
     */
    fun sync(root: View) {
        syncs++
        val found = ArrayList<SurfaceView>(2)
        val textures = ArrayList<TextureView>(2)
        collect(root, found, textures)

        // 1) 新出现的 SurfaceView：记录尺寸 → 占位 → 搬家
        for (sv in found) {
            if (bridged.containsKey(sv)) continue
            val parent = sv.parent as? ViewGroup
            if (parent == null) {
                log("Surface 桥：${sv.javaClass.simpleName} 没有父容器，跳过")
                continue
            }
            val index = parent.indexOfChild(sv)
            val lp = sv.layoutParams
            val w = sv.width
            val h = sv.height
            // 搬家前先记下它当前在 guest 树里的坐标（此时它的 left/top 是有效的），
            // 占位视图要等下一次 layout 才有位置，第一帧就靠这个兜底。
            val initialRect = rectInRoot(sv, root)
            runCatching {
                parent.removeViewAt(index)
                val placeholder = View(parent.context).apply {
                    // 占位保持原尺寸：guest 布局、滚动、命中测试都不受影响
                    layoutParams = lp
                    minimumWidth = w
                    minimumHeight = h
                }
                parent.addView(placeholder, index, lp)
                overlay.addView(sv, FrameLayout.LayoutParams(1, 1))
                bridged[sv] = Bridged(sv, placeholder, w, h, initialRect)
                // guest 树变了，让宿主渲染视图下一帧重新 measure/layout
                runCatching { root.requestLayout() }
                log(
                    "Surface 桥：已接管 ${sv.javaClass.simpleName} " +
                        "（原尺寸 ${w}x$h，占位保持布局，图层移入宿主窗口）",
                )
            }.onFailure {
                log("Surface 桥：接管失败 ${it.javaClass.simpleName}: ${it.message}")
            }
        }

        // 2) 位置同步（跟着占位算，因为 SurfaceView 自己已经不在 guest 树里）
        for ((sv, record) in bridged.entries.toList()) {
            if (overlay.indexOfChild(sv) < 0) {
                bridged.remove(sv)
                lastRect.remove(sv)
                continue
            }
            position(sv, record, root)
        }

        // 3) TextureView 只提示（搬出去更脆：依赖完成回调与硬件层）
        if (textures.isNotEmpty() && textures.size != lastTextureCount) {
            lastTextureCount = textures.size
            log(
                "Surface 桥：发现 ${textures.size} 个 TextureView（不搬运，画面可能缺失）" +
                    "，类型=${textures.map { it.javaClass.simpleName }.distinct()}",
            )
        }
    }

    /** 页面销毁时把搬出去的 SurfaceView 摘掉，避免图层/引用留给下一页。 */
    fun detachAll() {
        for (sv in bridged.keys.toList()) {
            runCatching {
                overlay.removeView(sv)
                log("Surface 桥：已摘除 ${sv.javaClass.simpleName}")
            }
        }
        bridged.clear()
        lastRect.clear()
        runCatching { overlay.removeAllViews() }
    }

    // ---------------------------------------------------------------- 内部

    private fun collect(view: View, surfaces: MutableList<SurfaceView>, textures: MutableList<TextureView>) {
        when (view) {
            // GLSurfaceView 也是 SurfaceView 的子类，一并按图层搬运处理
            is SurfaceView -> surfaces += view
            is TextureView -> textures += view
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) collect(view.getChildAt(i), surfaces, textures)
        }
    }

    private fun position(sv: SurfaceView, record: Bridged, root: View) {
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
        val previous = lastRect[sv]
        if (previous == mapped) return
        lastRect[sv] = mapped

        val params = sv.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(1, 1)
        if (mapped.isEmpty) {
            params.width = 1
            params.height = 1
            sv.visibility = View.INVISIBLE
        } else {
            params.width = mapped.width
            params.height = mapped.height
            params.leftMargin = mapped.left
            params.topMargin = mapped.top
            sv.visibility = View.VISIBLE
        }
        sv.layoutParams = params
        if (syncs <= 3 || syncs % 300 == 0) {
            log("Surface 桥：位置 $mapped（guest ${root.width}x${root.height} → 视图 ${renderView.width}x${renderView.height}）")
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
