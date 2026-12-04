import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestProviderHost.kt'
s = io.open(p, encoding='utf-8').read()

old = '''            runCatching {
                info.applicationInfo?.let { fillApplicationInfo(it) }
                info.packageName = app.packageName

                val clazz = loader.loadClass(className)
                if (!ContentProvider::class.java.isAssignableFrom(clazz)) {
                    error("不是 ContentProvider")
                }
                val provider = clazz.getDeclaredConstructor().newInstance() as ContentProvider
                provider.attachInfo(context, info)
                val ok = provider.onCreate()
                if (!ok) error("onCreate 返回 false")
                // 只建实例还不够：ContentResolver 走的是
                // ActivityThread.acquireProvider → IActivityManager.getContentProvider，
                // 查的是 ActivityThread.mProviderMap。不挂进去，guest 自己 provider 上的
                // query 会拿到 null cursor（microG 设置页实测直接崩）。
                // AMS 代理要能直接回答 getContentProvider（首次解析必须走这条路）
                GuestProviderRegistry.register(provider, info)
                val regError = registerWithActivityThread(provider, info, context)
                if (regError != null) log("provider $className 未入 mProviderMap（AMS 层已可应答）：$regError")
                created += className
            }.onFailure {
                failed += className to "${it.javaClass.simpleName}: ${it.message}"
            }
        }'''

new = '''            // 只登记"怎么建"，不立刻建：guest 的 provider 之间有依赖
            // （microG 的 ProfileProvider.onCreate 会去查 SettingsProvider，
            //  而后者在 manifest 里排在后面）。谁被查到就现建谁。
            GuestProviderRegistry.register(info) {
                info.applicationInfo?.let { fillApplicationInfo(it) }
                info.packageName = app.packageName

                val clazz = loader.loadClass(className)
                if (!ContentProvider::class.java.isAssignableFrom(clazz)) {
                    error("不是 ContentProvider")
                }
                val provider = clazz.getDeclaredConstructor().newInstance() as ContentProvider
                provider.attachInfo(context, info)
                val ok = provider.onCreate()
                if (!ok) error("onCreate 返回 false")
                // 顺手填本进程的 mProviderMap（首次解析靠 AMS 代理应答，
                // 后续同进程复用靠这张表，两条路都通才稳）
                val regError = registerWithActivityThread(provider, info, context)
                if (regError != null) log("provider $className 未入 mProviderMap（AMS 层已可应答）：$regError")
                provider
            }
        }

        // 预热：按 manifest 顺序尝试建一遍，让启动期就能发现坏 provider；
        // 顺序导致的依赖问题由上面的按需创建兜底。
        providers.forEach { info ->
            val className = info.name ?: return@forEach
            val authority = info.authority?.split(';')?.firstOrNull()?.trim()
            if (authority.isNullOrEmpty()) return@forEach
            GuestProviderRegistry.warmUp(authority)
                .onSuccess { created += className }
                .onFailure { failed += className to "${it.javaClass.simpleName}: ${it.message}" }
        }'''
assert old in s, 'install 主体未找到'
s = s.replace(old, new, 1)

s = s.replace('''                "可应答 authority=${GuestProviderRegistry.authorities()}",''',
              '''                "可应答 authority=${GuestProviderRegistry.authorities()}；" +
                "已建实例=${GuestProviderRegistry.instanceCount()}",''', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestProviderHost uses lazy creation')
