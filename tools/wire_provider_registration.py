import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestProviderHost.kt'
s = io.open(p, encoding='utf-8').read()

# 1) 创建成功后挂进 ActivityThread
old = '''                val provider = clazz.getDeclaredConstructor().newInstance() as ContentProvider
                provider.attachInfo(context, info)
                val ok = provider.onCreate()
                if (!ok) error("onCreate 返回 false")
                created += className'''
new = '''                val provider = clazz.getDeclaredConstructor().newInstance() as ContentProvider
                provider.attachInfo(context, info)
                val ok = provider.onCreate()
                if (!ok) error("onCreate 返回 false")
                // 只建实例还不够：ContentResolver 走的是
                // ActivityThread.acquireProvider → IActivityManager.getContentProvider，
                // 查的是 ActivityThread.mProviderMap。不挂进去，guest 自己 provider 上的
                // query 会拿到 null cursor（microG 设置页实测直接崩）。
                val regError = registerWithActivityThread(provider, info, context)
                if (regError != null) error("挂 ActivityThread 失败：$regError")
                created += className'''
assert old in s
s = s.replace(old, new, 1)

# 2) 实现 registerWithActivityThread
anchor = '''    /**
     * 探测把 guest provider 挂进 `ActivityThread` 的可用入口。'''
impl = '''    /**
     * 把已创建好的 guest provider 注册进 `ActivityThread.mProviderMap`。
     *
     * 走框架自己的 `installProvider(Context, ContentProviderHolder, ProviderInfo,
     * boolean noisy, boolean noReleaseNeeded, boolean stable)`：传一个已经带好
     * `IContentProvider` 的 holder，框架只做注册、不重新实例化，因此不会二次
     * `onCreate`，也不会丢我们 attach 的 guest Context。
     *
     * @return null 表示成功，否则是失败原因。
     */
    private fun registerWithActivityThread(
        provider: ContentProvider,
        info: ProviderInfo,
        context: Context,
    ): String? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        val current = at.getMethod("currentActivityThread").invoke(null)
            ?: return "currentActivityThread 为 null"

        val getIcp = ContentProvider::class.java.getDeclaredMethod("getIContentProvider")
        getIcp.isAccessible = true
        val icp = getIcp.invoke(provider) ?: return "getIContentProvider 返回 null"

        val holderCls = Class.forName("android.app.ContentProviderHolder")
        val holder = holderCls
            .getDeclaredConstructor(ProviderInfo::class.java)
            .newInstance(info)
        val providerField = holderCls.getDeclaredField("provider")
        providerField.isAccessible = true
        providerField.set(holder, icp)
        runCatching {
            val noRelease = holderCls.getDeclaredField("noReleaseNeeded")
            noRelease.isAccessible = true
            noRelease.setBoolean(holder, true)
        }

        val install = at.getDeclaredMethod(
            "installProvider",
            Context::class.java,
            holderCls,
            ProviderInfo::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        )
        install.isAccessible = true
        install.invoke(current, context, holder, info, false, true, false)
        null
    }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" }

''' + anchor
assert anchor in s
s = s.replace(anchor, impl, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('provider registration implemented')
