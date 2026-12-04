import io

# 1) ProxyActivity：把宿主键盘事件转给 guest
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\proxy\ProxyActivity.kt'
s = io.open(p, encoding='utf-8').read()

old = '''    override fun onPause() {
        guestHost?.pause()
        super.onPause()
    }'''
new = '''    /**
     * 键盘事件转发。
     *
     * guest 的窗口不在 WMS 里，拿不到任何输入事件，所以硬键盘（以及
     * `adb shell input text` 注入的按键）只会打到宿主窗口。这里统一转给 guest 视图树，
     * WebView 输入框、EditText 才有反应。
     *
     * 触摸走 [GuestRenderView] 的绘制桥，键盘走这里，两条输入路径都补齐。
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val handled = guestHost?.dispatchKeyEvent(event) ?: false
        return handled || super.dispatchKeyEvent(event)
    }

    override fun onPause() {
        guestHost?.pause()
        super.onPause()
    }'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('ProxyActivity dispatches key events')

# 2) GuestActivityHost：实现 dispatchKeyEvent
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(p, encoding='utf-8').read()

anchor = '''    fun pause() = guard { guest?.let { invokeLifecycle(it, "onPause") } }'''
impl = '''    /**
     * 把宿主的键盘事件交给 guest。
     *
     * 顺序与真实框架一致：先给当前焦点的 View（`decorView.dispatchKeyEvent` 自己会
     * 下发给焦点 View），未被消费再给 Activity 的 `onKeyDown`（走 `dispatchKeyEvent`）。
     */
    fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        val activity = guest ?: return false
        val decor = activity.window?.decorView ?: return false
        if (runCatching { decor.dispatchKeyEvent(event) }.getOrDefault(false)) {
            keyEvents++
            if (keyEvents <= 20) {
                com.tony.opengbox.core.engine.logger.Logger.i(
                    "KEY 已交给 guest 视图：" + event.keyCode + " action=" + event.action,
                )
            }
            return true
        }
        return runCatching { activity.dispatchKeyEvent(event) }.getOrDefault(false)
    }

''' + anchor
assert anchor in s
s = s.replace(anchor, impl, 1)

s = s.replace('''    /** 等待分发 AttachInfo 的 guest 视图（宿主 onResume 后处理）。 */''',
              '''    /** 键盘事件计数（日志限流）。 */
    private var keyEvents = 0

    /** 等待分发 AttachInfo 的 guest 视图（宿主 onResume 后处理）。 */''', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestActivityHost.dispatchKeyEvent added')
