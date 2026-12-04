import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(p, encoding='utf-8').read()

old = '''                steps += "资源归属：同份Resources=${actRes === guestRes} " +
                    "同AssetManager=${actRes.assets === guestRes.assets} " +
                    "0x7f080083 名称=$name 取值=$valueProbe；" +
                    "baseContext=${base?.javaClass?.name} base===GuestContext=${base === instance.context} " +
                    "activity.mResources=${mResourcesField?.javaClass?.name} " +
                    "themeRes=${runCatching { activity.theme }.getOrNull()?.let { "ok" } ?: "无"}"'''
new = '''                val chain = StringBuilder()
                var c: android.content.Context? = base
                var depth = 0
                while (c != null && depth < 6) {
                    chain.append(c.javaClass.name)
                    chain.append(if (runCatching { c.resources === guestRes }.getOrDefault(false)) "[guest]" else "[host]")
                    chain.append(" ← ")
                    c = (c as? android.content.ContextWrapper)?.baseContext
                    depth++
                }
                steps += "资源归属：同份Resources=${actRes === guestRes} " +
                    "同AssetManager=${actRes.assets === guestRes.assets} " +
                    "0x7f080083 名称=$name 取值=$valueProbe；" +
                    "mResources=${mResourcesField?.javaClass?.name}；base 链：$chain"'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('base chain diag added')
