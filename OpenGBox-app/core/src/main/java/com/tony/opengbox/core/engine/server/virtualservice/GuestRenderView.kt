package com.tony.opengbox.core.engine.server.virtualservice

import android.content.Context
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup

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

    /** 上一帧的节点数：变化即打印，用于捕捉页面切换。 */
    private var lastNodes = -1

    /**
     * SurfaceView 的宿主 overlay（与渲染视图同尺寸、叠加在上方）。
     *
     * 由 `GuestActivityHost` 创建并注入：SurfaceView 的画面由 SurfaceFlinger 合成，
     * 不在 `View.draw` 里，所以必须把它搬进真实窗口（见 [com.tony.opengbox.core.engine.render.SurfaceBridge]）。
     */
    var surfaceOverlay: android.view.ViewGroup? = null
        set(value) {
            bridge?.detachAll()
            field = value
            bridge = if (value is android.widget.FrameLayout) {
                com.tony.opengbox.core.engine.render.SurfaceBridge(
                    overlay = value,
                    renderView = this,
                ) { line -> com.tony.opengbox.core.engine.logger.Logger.i(line) }
            } else {
                null
            }
        }

    private var bridge: com.tony.opengbox.core.engine.render.SurfaceBridge? = null

    /** 供诊断：当前接管了几个 SurfaceView。 */
    fun bridgedSurfaceCount(): Int = bridge?.bridgedCount() ?: 0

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
        // 只要 guest 树请求过布局就重排，而不是"只在根尺寸变化时"重排。
        //
        // 这是动态页面的命脉：Fragment 切换、RecyclerView 更新、对话框、软键盘
        // 都只会在子树里 requestLayout，根尺寸不变。早期只在根尺寸变化时才
        // measure/layout，结果新加的 Fragment 容器永远是 0x0 —— 页面一片白，
        // 而树里明明有节点。
        // 前 300 帧无条件重排：Compose 这条链要"组合 → 测量 → 布局"好几拍才稳定，
        // 而 AndroidComposeView 在组合完成前不会主动 requestLayout，靠 isLayoutRequested
        // 判断会一直错过时机（现象就是 ComposeView 永久 0x0、整屏白）。
        // 经典 View 页面本来就会 requestLayout，多量几次的代价可以忽略。
        val needsLayout = frames < 300 || guest.isLayoutRequested ||
            guest.width != width || guest.height != height
        if (needsLayout) {
            guest.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
            guest.layout(0, 0, width, height)
        }
        frames++
        // SurfaceView 图层同步：页面切换/滚动都会改变它的位置，但它的画面不经过本 canvas，
        // 所以这里只负责"把它摆到正确的位置"。每 10 帧扫一次，避免大树上每帧遍历。
        if (frames % 10 == 1) {
            runCatching { bridge?.sync(guest) }
        }
        // 每 30 帧统计一次：页面切换（Fragment/新 Activity）只看 600 帧节流会漏掉，
        // 而尺寸/可见性是判断"树在但画不出来"的唯一线索。
        if (frames <= 2 || frames % 30 == 0) {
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
                    if (names.size < 30) {
                        // 尺寸与可见性是判断"画不出来"的关键：节点在树上但 0x0 或 GONE
                        // 时，屏幕就是一片背景色。
                        names.add(
                            v.javaClass.simpleName + "@" + depth +
                                "[" + v.width + "x" + v.height + " v=" + v.visibility + "]",
                        )
                    }
                    if (v is android.view.ViewGroup) {
                        for (i in 0 until v.childCount) collect(v.getChildAt(i), depth + 1)
                    }
                }
                collect(guest, 0)
            }
            val changed = nodes != lastNodes
            lastNodes = nodes
            if (changed || frames <= 2 || frames % 600 == 0) com.tony.opengbox.core.engine.logger.Logger.i(
                "TREE frame=" + frames + " nodes=" + nodes + " depth=" + maxDepth +
                    " compose=" + (composeView?.let {
                        it.javaClass.simpleName + " " + it.width + "x" + it.height + composeState(it)
                    } ?: "none") +
                    " root=" + guest.width + "x" + guest.height + " view=" + names.joinToString(","),
            )
        }
        guest.draw(canvas)
        // 先保证画面能持续刷新（列表滚动/动画），后续改为按 guest 的重绘请求触发
        postInvalidateOnAnimation()
    }

    private var touches = 0

    init {
        // 必须可点击/可聚焦：ViewGroup 在派发触摸时会跳过"既不可点击也没有
        // 触摸监听器"的子 View，光标拿不到事件，界面就变成一张死图。
        isClickable = true
        isFocusable = true
    }

    /** 从根开始沿"包含该点且可见"的子视图一路下探，打印命中的 View 链。 */
    private fun hitChain(root: View, x: Float, y: Float): String {
        val sb = StringBuilder()
        var v: View? = root
        var ox = 0f
        var oy = 0f
        var depth = 0
        while (v != null && depth < 14) {
            sb.append(v.javaClass.simpleName)
                .append("[c=").append(if (v.isClickable) 1 else 0)
                .append(",e=").append(if (v.isEnabled) 1 else 0)
                .append(",s=").append(v.visibility)
                .append(",").append(v.width).append('x').append(v.height)
                .append("] ")
            val group = v as? ViewGroup ?: break
            var next: View? = null
            for (i in 0 until group.childCount) {
                val c = group.getChildAt(i)
                if (c.visibility != View.VISIBLE) continue
                val l = ox + c.left
                val t = oy + c.top
                if (x >= l && x < ox + c.right && y >= t && y < oy + c.bottom) {
                    next = c
                    ox = l
                    oy = t
                }
            }
            v = next
            depth++
        }
        return sb.toString()
    }

    /** 触摸转发：把宿主坐标直接交给 guest（两者同尺寸同原点）。 */
    override fun onTouchEvent(event: MotionEventCompat): Boolean {
        val guest = guestView ?: return super.onTouchEvent(event)
        // guest 树要按当前尺寸布局好才谈得上命中测试
        if (guest.width != width || guest.height != height) {
            guest.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
            guest.layout(0, 0, width, height)
        }
        val handled = runCatching { guest.dispatchTouchEvent(event) }.getOrElse { false }
        if (event.actionMasked == android.view.MotionEvent.ACTION_UP && touches <= 30) {
            // 命中链：点不到东西时先看这一跳到底落在哪个 View 上、它可不可点
            runCatching {
                com.tony.opengbox.core.engine.logger.Logger.i(
                    "HIT " + hitChain(guest, event.x, event.y),
                )
            }
        }
        touches++
        if (touches <= 30) {
            com.tony.opengbox.core.engine.logger.Logger.i(
                "TOUCH " + android.view.MotionEvent.actionToString(event.actionMasked) +
                    " at=" + event.x.toInt() + "," + event.y.toInt() +
                    " handled=" + handled +
                    " guest=" + guest.javaClass.simpleName + " " + guest.width + "x" + guest.height,
            )
        }
        return handled || super.onTouchEvent(event)
    }

    /**
     * Compose 视图的"组合状态"诊断：读 mComposition / composition 等字段。
     *
     * 用来区分两种白屏：
     * - 字段为 null → Compose **根本没开始组合**（WindowRecomposer 没建起来 / 没有 owner）；
     * - 字段非 null → 组合成功，只是内容为空（数据没到）。
     */
    private fun composeState(view: android.view.View): String {
        val names = listOf("mComposition", "composition", "mRecomposer", "windowRecomposer")
        val parts = names.mapNotNull { name ->
            var cls: Class<*>? = view.javaClass
            while (cls != null) {
                val f = runCatching { cls.getDeclaredField(name) }.getOrNull()
                if (f != null) {
                    f.isAccessible = true
                    val value = runCatching { f.get(view) }.getOrNull()
                    return@mapNotNull name + "=" + (value?.javaClass?.simpleName ?: "null")
                }
                cls = cls.superclass
            }
            null
        }
        val childView = (view as? android.view.ViewGroup)?.let { g ->
            if (g.childCount > 0) g.getChildAt(0) else null
        }
        val childParts = childView?.let { cv ->
            listOf("mComposition", "composition", "mRecomposer").mapNotNull { name ->
                var cls: Class<*>? = cv.javaClass
                while (cls != null) {
                    val f = runCatching { cls.getDeclaredField(name) }.getOrNull()
                    if (f != null) {
                        f.isAccessible = true
                        val value = runCatching { f.get(cv) }.getOrNull()
                        return@mapNotNull name + "=" + (value?.javaClass?.simpleName ?: "null")
                    }
                    cls = cls.superclass
                }
                null
            }.joinToString(",")
        } ?: ""
        val child = (childView?.javaClass?.simpleName ?: "none") + "[" + childParts + "]"
        return " {" + parts.joinToString(",") + " child=" + child + " attached=" + view.isAttachedToWindow + "}"
    }
}

/** 让签名与 android.view.MotionEvent 对齐（避免额外 import 冲突）。 */
typealias MotionEventCompat = android.view.MotionEvent
