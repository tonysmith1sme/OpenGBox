import io

# 1) AmHook：命中容器跳转时打点
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\systemservice\AmHook.kt'
s = io.open(p, encoding='utf-8').read()
old = '''                args[intentIdx] = proxyIntent
                if (callingIdx >= 0) args[callingIdx] = hostPackage'''
new = '''                args[intentIdx] = proxyIntent
                if (callingIdx >= 0) args[callingIdx] = hostPackage
                com.tony.opengbox.core.engine.proxy.ContainerLaunchSignal.bump()'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('AmHook signal added')

# 2) GuestActivityHost：onCreate 被打断且已跳转 → 关闭本页
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(p, encoding='utf-8').read()

old = '''            val createError = runCatching {
                invokeLifecycle(activity, "onCreate", Bundle::class.java to null)
            }.exceptionOrNull()'''
new = '''            val launchesBefore = com.tony.opengbox.core.engine.proxy.ContainerLaunchSignal.snapshot()
            val createError = runCatching {
                invokeLifecycle(activity, "onCreate", Bundle::class.java to null)
            }.exceptionOrNull()'''
assert old in s
s = s.replace(old, new, 1)

old2 = '''                    steps += "非致命：onCreate 期间身份校验失败（${root.javaClass.simpleName}: ${root.message?.take(120)}），继续"'''
new2 = '''                    steps += "非致命：onCreate 期间身份校验失败（${root.javaClass.simpleName}: ${root.message?.take(120)}），继续"
                    // 如果这个页面在异常之前已经发起了新的容器页跳转（典型：路由页
                    // startActivity 后还要 finish，但 finish 前被 Toast 加窗失败打断），
                    // 就必须替它关掉本页 —— 否则本进程稍后 resume 时这张空页会盖住新页。
                    val jumped = com.tony.opengbox.core.engine.proxy.ContainerLaunchSignal.snapshot() >
                        launchesBefore
                    if (jumped) {
                        steps += "guest 已跳转但 onCreate 被打断 → 关闭本页（避免盖住新页）"
                        runCatching { host.finish() }
                    }'''
assert old2 in s
s = s.replace(old2, new2, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestActivityHost compensation added')
