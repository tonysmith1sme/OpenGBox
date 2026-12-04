import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(p, encoding='utf-8').read()

anchor = '''            if (info.theme != 0) {
                runCatching { activity.setTheme(info.theme) }
            }'''
diag = anchor + '''

            // 诊断：guest Activity 真正用到的 Resources 是不是我们为它建的那份。
            // AppCompat 的 ResourceManagerInternal 在 createDrawableIfNeeded 里直接
            // context.getDrawable(id)，若这里拿到的是宿主 Resources，
            // 任何 R.xxx 都会以 Resources$NotFoundException 出现（而 AssetManager 探针正常）。
            runCatching {
                val guestRes = instance.context.resources
                val actRes = activity.resources
                val name = runCatching { actRes.getResourceEntryName(0x7f080083) }
                    .getOrElse { "缺失(${it.javaClass.simpleName})" }
                val valueProbe = runCatching {
                    val tv = android.util.TypedValue()
                    actRes.getValue(0x7f080083, tv, true)
                    "ok:${tv.string}"
                }.getOrElse { "失败(${it.javaClass.simpleName})" }
                steps += "资源归属：同份Resources=${actRes === guestRes} " +
                    "同AssetManager=${actRes.assets === guestRes.assets} " +
                    "0x7f080083 名称=$name 取值=$valueProbe"
            }'''
assert anchor in s, 'anchor 未找到'
s = s.replace(anchor, diag, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('resource ownership diag added')
