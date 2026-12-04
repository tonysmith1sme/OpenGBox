import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\context\GuestContext.kt'
s = io.open(p, encoding='utf-8').read()

old = '''    override fun getSystemService(name: String): Any? {
        val service = super.getSystemService(name)
        if (name == android.content.Context.WINDOW_SERVICE &&
            service is android.view.WindowManager &&
            isToastPresenterCaller()
        ) {
            return SilentToastWindowManager(service)
        }
        return service
    }'''
new = '''    override fun getSystemService(name: String): Any? {
        val service = super.getSystemService(name)
        if (name == android.content.Context.WINDOW_SERVICE) {
            val toast = isToastPresenterCaller()
            windowProbe++
            if (windowProbe <= 30) {
                val frames = Thread.currentThread().stackTrace
                    .take(6).joinToString(" < ") { it.className.substringAfterLast('.') }
                onLog("window 服务请求 #$windowProbe toast=$toast 栈=$frames")
            }
            if (service is android.view.WindowManager && toast) {
                return SilentToastWindowManager(service)
            }
        }
        return service
    }'''
assert old in s
s = s.replace(old, new, 1)

s = s.replace('''    /** 容器内的 Service 宿主（由 [GuestActivityHost] 在启动时挂上）。 */''',
              '''    /** window 服务请求计数（诊断日志限流）。 */
    private var windowProbe = 0

    /** 容器内的 Service 宿主（由 [GuestActivityHost] 在启动时挂上）。 */''', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('window service probe added')
