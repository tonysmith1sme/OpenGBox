import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(p, encoding='utf-8').read()

old = '''    fun resume() {
        guard { guest?.let { invokeLifecycle(it, "onResume") } }'''
new = '''    fun resume() {
        // 容器页必须跟随 guest 的生命周期：guest 自己已经 finish 了（典型是
        // "跳转到新页面然后 finish()" 的路由页），宿主页就不能再活着——
        // 它会在本进程 resume 时盖到刚打开的新页面上面，用户看到的是空页/诊断页。
        val current = guest
        if (current != null && current.isFinishing && !host.isFinishing) {
            com.tony.opengbox.core.engine.logger.Logger.i(
                "guest 已 finish（${current.javaClass.simpleName}）→ 关闭容器页",
            )
            runCatching { host.finish() }
            return
        }
        guard { guest?.let { invokeLifecycle(it, "onResume") } }'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('resume follows guest finishing')
