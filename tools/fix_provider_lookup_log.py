import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\systemservice\AmHook.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        if (method.name == "getContentProvider") {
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
        }'''
new = '''        if (method.name.startsWith("getContentProvider")) {
            val authority = args.firstOrNull { it is String } as? String
            val holder = authority?.let {
                com.tony.opengbox.core.engine.server.virtualservice
                    .GuestProviderRegistry.holderFor(it)
            }
            providerLookups++
            if (holder != null) {
                log("$label.${method.name} 容器应答：$authority")
                return holder
            }
            if (providerLookups <= 40) {
                log("$label.${method.name} 未命中：$authority（转发给系统）")
            }
            return null
        }'''
assert old in s
s = s.replace(old, new, 1)

s = s.replace('''    private var installed: Any? = null''',
              '''    private var installed: Any? = null

    /** getContentProvider 调用计数（日志限流）。 */
    private var providerLookups = 0''', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('getContentProvider logging improved')
