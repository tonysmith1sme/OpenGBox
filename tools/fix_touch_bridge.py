import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestRenderView.kt'
s = io.open(p, encoding='utf-8').read()

old = '''    /** 触摸转发：把宿主坐标直接交给 guest（两者同尺寸同原点）。 */
    override fun onTouchEvent(event: MotionEventCompat): Boolean =
        guestView?.dispatchTouchEvent(event) ?: super.onTouchEvent(event)'''

new = '''    private var touches = 0

    init {
        // 必须可点击/可聚焦：ViewGroup 在派发触摸时会跳过"既不可点击也没有
        // 触摸监听器"的子 View，光标拿不到事件，界面就变成一张死图。
        isClickable = true
        isFocusable = true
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
    }'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('touch bridge instrumented')
