import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(p, encoding='utf-8').read()

old = '''                steps += "资源归属：同份Resources=${actRes === guestRes} " +
                    "同AssetManager=${actRes.assets === guestRes.assets} " +
                    "0x7f080083 名称=$name 取值=$valueProbe"'''
new = '''                val base = runCatching { (activity as android.content.ContextWrapper).baseContext }.getOrNull()
                val mResourcesField = runCatching {
                    val f = Activity::class.java.getDeclaredField("mResources")
                    f.isAccessible = true
                    f.get(activity)
                }.getOrNull()
                steps += "资源归属：同份Resources=${actRes === guestRes} " +
                    "同AssetManager=${actRes.assets === guestRes.assets} " +
                    "0x7f080083 名称=$name 取值=$valueProbe；" +
                    "baseContext=${base?.javaClass?.name} base===GuestContext=${base === instance.context} " +
                    "activity.mResources=${mResourcesField?.javaClass?.name} " +
                    "themeRes=${runCatching { activity.theme }.getOrNull()?.let { "ok" } ?: "无"}"'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('deep ownership diag added')
