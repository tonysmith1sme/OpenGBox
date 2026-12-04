import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestRenderView.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        val handled = runCatching { guest.dispatchTouchEvent(event) }.getOrElse { false }'''
new = '''        val handled = runCatching { guest.dispatchTouchEvent(event) }.getOrElse { false }
        if (event.actionMasked == android.view.MotionEvent.ACTION_UP && touches <= 30) {
            // 命中链：点不到东西时先看这一跳到底落在哪个 View 上、它可不可点
            runCatching {
                com.tony.opengbox.core.engine.logger.Logger.i(
                    "HIT " + hitChain(guest, event.x, event.y),
                )
            }
        }'''
assert old in s
s = s.replace(old, new, 1)

anchor = '''    /** 触摸转发：把宿主坐标直接交给 guest（两者同尺寸同原点）。 */'''
helper = '''    /** 从根开始沿"包含该点且可见"的子视图一路下探，打印命中的 View 链。 */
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

''' + anchor
assert anchor in s
s = s.replace(anchor, helper, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('hit chain diagnostic added')
