package com.tony.opengbox.core.engine.server.virtualservice

import android.content.Context
import android.graphics.Canvas
import android.view.View

/**
 * guest 视图的绘制桥（R34）。
 *
 * 背景：真机已经证明 —— guest 的 decorView 尺寸/可见性/AttachInfo 全都正确，
 * 但屏幕不显示任何内容。原因是 Android 的绘制必须由**真实的 ViewRootImpl.performTraversals**
 * 驱动，而 guest 的 View 树绑在它自己那个不可见的窗口上，`dispatchAttachedToWindow`
 * 只能补上 AttachInfo，补不上遍历循环。
 *
 * 这个 View 的做法很直接：**由宿主来驱动绘制** ——
 * 宿主把 [guestView] measure/layout 到自己的尺寸，然后在 `onDraw` 里调用
 * `guestView.draw(canvas)`。`View.draw` 会递归绘制整棵子树，所以 guest 的界面
 * 会真正画到宿主的 canvas 上。
 *
 * 代价与后续：
 * - 软件绘制路径（无硬件加速的图层优势），对 Play Store 这类列表界面够用；
 * - 动画/滚动需要持续重绘，这里先用 `postInvalidateOnAnimation` 兜住，
 *   后续可换成只在 guest 请求重绘时 invalidate（挂 ViewTreeObserver.OnDrawListener）；
 * - 触摸事件需要按坐标转发给 guest（下一步做，先保证画面对）。
 */
class GuestRenderView(context: Context) : View(context) {

    private var frames = 0

    var guestView: View? = null
        set(value) {
            field = value
            if (value != null) {
                (value.parent as? android.view.ViewGroup)?.removeView(value)
            }
            requestLayout()
            invalidate()
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        guestView?.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        guestView?.layout(0, 0, r - l, b - t)
    }

    override fun onDraw(canvas: Canvas) {
        val guest = guestView ?: return
        if (guest.width != width || guest.height != height) {
            guest.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
            guest.layout(0, 0, width, height)
        }
        frames++
        if (frames <= 2 || frames % 600 == 0) {
            var nodes = 0
            var maxDepth = 0
            var composeView: android.view.View? = null
            fun walk(v: android.view.View, depth: Int) {
                nodes++
                if (depth > maxDepth) maxDepth = depth
                if (composeView == null && v.javaClass.name.contains("ComposeView")) composeView = v
                if (v is android.view.ViewGroup) {
                    for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
                }
            }
            runCatching { walk(guest, 0) }
            val names = ArrayList<String>()
            runCatching {
                fun collect(v: android.view.View, depth: Int) {
                    if (names.size < 12) names.add(v.javaClass.simpleName + "@" + depth)
                    if (v is android.view.ViewGroup) {
                        for (i in 0 until v.childCount) collect(v.getChildAt(i), depth + 1)
                    }
                }
                collect(guest, 0)
            }
            com.tony.opengbox.core.engine.logger.Logger.i(
                "TREE frame=" + frames + " nodes=" + nodes + " depth=" + maxDepth +
                    " compose=" + (composeView?.let { it.javaClass.simpleName + " " + it.width + "x" + it.height } ?: "none") +
                    " root=" + guest.width + "x" + guest.height + " view=" + names.joinToString(","),
            )
        }
        guest.draw(canvas)
        // 先保证画面能持续刷新（列表滚动/动画），后续改为按 guest 的重绘请求触发
        postInvalidateOnAnimation()
    }

    /** 触摸转发：把宿主坐标直接交给 guest（两者同尺寸同原点）。 */
    override fun onTouchEvent(event: MotionEventCompat): Boolean =
        guestView?.dispatchTouchEvent(event) ?: super.onTouchEvent(event)
}

/** 让签名与 android.view.MotionEvent 对齐（避免额外 import 冲突）。 */
typealias MotionEventCompat = android.view.MotionEvent
