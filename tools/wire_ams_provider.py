import io

# 1) GuestProviderHost 登记到注册表
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestProviderHost.kt'
s = io.open(p, encoding='utf-8').read()

old = '''                val regError = registerWithActivityThread(provider, info, context)'''
new = '''                // AMS 代理要能直接回答 getContentProvider（首次解析必须走这条路）
                GuestProviderRegistry.register(provider, info)
                val regError = registerWithActivityThread(provider, info, context)'''
assert old in s
s = s.replace(old, new, 1)

# 注册成功即可，installProvider 失败不该让 provider 报废：AMS 层已经能应答
old2 = '''                if (regError != null) error("挂 ActivityThread 失败：$regError")'''
new2 = '''                if (regError != null) log("provider $className 未入 mProviderMap（AMS 层已可应答）：$regError")'''
assert old2 in s
s = s.replace(old2, new2, 1)

s = s.replace('''        log("provider 初始化：成功 ${created.size} / 失败 ${failed.size}")''',
              '''        log(
            "provider 初始化：成功 ${created.size} / 失败 ${failed.size}；" +
                "可应答 authority=${GuestProviderRegistry.authorities().take(6)}",
        )''', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestProviderHost registers into registry')

# 2) AmHook：拦 getContentProvider
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\systemservice\AmHook.kt'
s = io.open(p, encoding='utf-8').read()

old = '''    private fun intercept(method: Method, args: Array<Any?>, label: String): Any? {
        if (!method.name.startsWith("startActivity")) return null'''
new = '''    private fun intercept(method: Method, args: Array<Any?>, label: String): Any? {
        // 容器内 ContentProvider 的首次解析：系统没有安装 guest 包，AMS 只会回答
        // "Failed to find provider info"，guest 拿到 null cursor。
        // 这里直接把容器里已经 onCreate 的 provider 作为 holder 返回。
        if (method.name == "getContentProvider") {
            val authority = args.firstOrNull { it is String } as? String
            if (authority != null) {
                val holder = com.tony.opengbox.core.engine.server.virtualservice
                    .GuestProviderRegistry.holderFor(authority)
                if (holder != null) {
                    log("getContentProvider 容器应答：$authority")
                    return holder
                }
            }
            return null
        }
        if (!method.name.startsWith("startActivity")) return null'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('AmHook intercepts getContentProvider')
