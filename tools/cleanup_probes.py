import io

# 1) 去掉 GuestAppInstance 里的临时资源探针，只保留 addAssetPath cookie（有长期诊断价值）
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\client\GuestAppInstance.kt'
s = io.open(p, encoding='utf-8').read()
old = '''        val res = Resources(am, host.resources.displayMetrics, host.resources.configuration)
        // 探针：AppCompat 的 checkVectorDrawableSetup 会取 R.drawable.abc_vector_test = 0x7f080083
        val probe = runCatching { res.getResourceEntryName(0x7f080083) }
            .getOrElse { "缺失(${it.javaClass.simpleName})" }
        val cfg = res.configuration
        log(
            "资源探针 0x7f080083 → $probe；config: densityDpi=${cfg.densityDpi} " +
                "locale=${cfg.locale} smallestWidthDp=${cfg.smallestScreenWidthDp}",
        )
        val valueProbe = runCatching {
            val tv = android.util.TypedValue()
            res.getValue(0x7f080083, tv, true)
            "type=0x%02x data=0x%x str=${tv.string}".format(tv.type, tv.data)
        }.getOrElse { "getValue 失败(${it.javaClass.simpleName})" }
        log("资源取值探针 0x7f080083：$valueProbe")
        return res'''
new = '''        return Resources(am, host.resources.displayMetrics, host.resources.configuration)'''
assert old in s, 'GuestAppInstance 探针块未找到'
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestAppInstance probe removed')

# 2) 去掉 GuestActivityHost 里的资源归属临时诊断
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(p, encoding='utf-8').read()
start = s.index('            // 诊断：guest Activity 真正用到的 Resources 是不是我们为它建的那份。')
end_marker = '''                    "mResources=${mResourcesField?.javaClass?.name}；base 链：$chain"'''
end = s.index(end_marker) + len(end_marker)
# 收尾到这个 runCatching 块的闭合大括号
tail = s[end:]
close = tail.index('            }')
s = s[:start] + s[end + close + len('            }'):]
# 去掉因此多出的空行
s = s.replace('\n\n\n            // 主题必须在 guest', '\n\n            // 主题必须在 guest')
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestActivityHost ownership diag removed')
