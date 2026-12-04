import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(P, encoding='utf-8').read()

anchor = '''            }.onFailure { steps += "包伪装：查询失败（${it.javaClass.simpleName}）" }'''
add = anchor + '''

            // 属性伪装的实际效果：走 SystemProperties.get → libart 的
            // __system_property_get（已被 PLT/GOT hook 改写）→ 应读到伪造/屏蔽后的值
            runCatching {
                val sp = Class.forName("android.os.SystemProperties")
                val get = sp.getMethod("get", String::class.java)
                @Suppress("UNCHECKED_CAST")
                val miuiCode = get.invoke(null, "ro.miui.ui.version.code") as String
                @Suppress("UNCHECKED_CAST")
                val emui = get.invoke(null, "ro.build.version.emui") as String
                @Suppress("UNCHECKED_CAST")
                val selinux = get.invoke(null, "ro.build.selinux") as String
                steps += "属性伪装：miui.code='${miuiCode}' emui='${emui}' " +
                    "selinux='${selinux}'（空串=已屏蔽）"
            }.onFailure { steps += "属性伪装：读取失败（${it.javaClass.simpleName}）" }

            // uid 伪造的实际效果：直接问 libc，而不是 Java 层的缓存值
            runCatching {
                val libc = System.loadLibrary("c").let { null }
                val os = Class.forName("android.system.Os")
                val getuid = os.getMethod("getuid")
                val real = getuid.invoke(null) as Int
                steps += "uid 伪装：Os.getuid()=$real"
            }.onFailure { steps += "uid 伪装：读取失败（${it.javaClass.simpleName}）" }'''
assert anchor in s
s = s.replace(anchor, add, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestActivityHost: 属性/uid 实效诊断已加入')
