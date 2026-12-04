import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(p, encoding='utf-8').read()

old = '''            if (info.theme != 0) {
                runCatching { activity.setTheme(info.theme) }
            }'''
new = '''            // 主题必须在 guest 的 onCreate 之前就落到 Activity 上：
            // AppCompatActivity 会校验 "You need to use a Theme.AppCompat theme"，
            // 校验用的是 `activity.getTheme()`，未设主题时拿到的是宿主默认主题。
            // manifest 里没给该组件写 theme 时回退到 application 级的 theme。
            val themeRes = info.theme.takeIf { it != 0 }
                ?: runCatching {
                    host.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
                        ?.applicationInfo?.theme
                }.getOrNull()?.takeIf { it != 0 }
                ?: 0
            if (themeRes != 0) {
                val err = runCatching { activity.setTheme(themeRes) }.exceptionOrNull()
                steps += "主题：0x${Integer.toHexString(themeRes)}" +
                    (err?.let { "（setTheme 失败：${it.javaClass.simpleName}）" } ?: "")
            } else {
                steps += "主题：manifest 未声明（沿用可用主题）"
            }'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('theme resolution patched')
