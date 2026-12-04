import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\context\GuestContext.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        // 目标在容器外：交给宿主
        runCatching {
            baseContext.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
        }.onFailure {
            if (it is ActivityNotFoundException) onLog("容器外没有可处理的应用：${intent.action}")
        }'''
new = '''        // 目标在容器外：交给宿主
        onLog(
            "startActivity → 宿主：comp=${intent.component?.flattenToShortString() ?: "(无)"} " +
                "action=${intent.action} pkg=${intent.`package`}",
        )
        runCatching {
            baseContext.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
        }.onFailure {
            if (it is ActivityNotFoundException) onLog("容器外没有可处理的应用：${intent.action}")
            else onLog("宿主 startActivity 失败：${it.javaClass.simpleName}: ${it.message}")
        }'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('host startActivity logging added')
