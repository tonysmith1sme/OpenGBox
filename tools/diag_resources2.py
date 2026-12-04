import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\client\GuestAppInstance.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        val res = Resources(am, host.resources.displayMetrics, host.resources.configuration)
        // 探针：AppCompat 的 checkVectorDrawableSetup 会取 R.drawable.abc_vector_test = 0x7f080083
        val probe = runCatching { res.getResourceEntryName(0x7f080083) }
            .getOrElse { "缺失(${it.javaClass.simpleName})" }
        log("资源探针 0x7f080083 → $probe")
        return res'''
new = '''        val res = Resources(am, host.resources.displayMetrics, host.resources.configuration)
        // 探针：AppCompat 的 checkVectorDrawableSetup 会取 R.drawable.abc_vector_test = 0x7f080083
        val probe = runCatching { res.getResourceEntryName(0x7f080083) }
            .getOrElse { "缺失(${it.javaClass.simpleName})" }
        val cfg = res.configuration
        log(
            "资源探针 0x7f080083 → $probe；config: densityDpi=${cfg.densityDpi} " +
                "sdk=${cfg.sdkVersion} locale=${cfg.locale} smallestWidthDp=${cfg.smallestScreenWidthDp}",
        )
        val valueProbe = runCatching {
            val tv = android.util.TypedValue()
            res.getValue(0x7f080083, tv, true)
            "type=0x%02x data=0x%x str=${tv.string}".format(tv.type, tv.data)
        }.getOrElse { "getValue 失败(${it.javaClass.simpleName})" }
        log("资源取值探针 0x7f080083：$valueProbe")
        return res'''
assert old in s, '探针块未找到'
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('resource value probe added')
