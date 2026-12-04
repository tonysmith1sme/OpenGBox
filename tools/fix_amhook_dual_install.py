import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\systemservice\AmHook.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        // API 29+ 用 ATMS；26–28 只有 AMS。两边都试，谁成功算谁。
        if (Build.VERSION.SDK_INT >= 29) {
            val r = installInto(
                holderName = "android.app.ActivityTaskManager",
                fieldName = "IActivityTaskManagerSingleton",
                ifaceName = "android.app.IActivityTaskManager",
                label = "ATMS",
            )
            if (r.installed) return r
        }
        val legacy = installInto(
            holderName = "android.app.ActivityManager",
            fieldName = "IActivityManagerSingleton",
            ifaceName = "android.app.IActivityManager",
            label = "AMS",
        )
        if (legacy.installed) return legacy

        return Result(false, "-", "未找到可代理的 AM 单例（hidden API 受限或字段改名）")'''

new = '''        // API 29+ 的 startActivity 走 ATMS，但 **ContentProvider 解析走的是 AMS**
        // （IActivityManager.getContentProvider）。只装 ATMS 的话容器内 provider 永远
        // 解析不到（日志里是 ActivityThread 的
        // "Failed to find provider info for <authority>"）。所以两份都要装。
        var atms: Result? = null
        if (Build.VERSION.SDK_INT >= 29) {
            atms = installInto(
                holderName = "android.app.ActivityTaskManager",
                fieldName = "IActivityTaskManagerSingleton",
                ifaceName = "android.app.IActivityTaskManager",
                label = "ATMS",
            )
        }
        val ams = installInto(
            holderName = "android.app.ActivityManager",
            fieldName = "IActivityManagerSingleton",
            ifaceName = "android.app.IActivityManager",
            label = "AMS",
        )

        val installedTargets = listOfNotNull(atms?.takeIf { it.installed }, ams.takeIf { it.installed })
        if (installedTargets.isEmpty()) {
            return Result(
                false,
                "-",
                "未找到可代理的 AM 单例（ATMS=${atms?.note ?: "-"}；AMS=${ams.note}）",
            )
        }
        return Result(
            true,
            installedTargets.joinToString("+") { it.target },
            installedTargets.joinToString("；") { "${it.target}:${it.note}" },
        )'''
assert old in s, 'install() 未找到'
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('AmHook installs both ATMS and AMS')

# 注册表日志打印全部 authority
p2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestProviderHost.kt'
s2 = io.open(p2, encoding='utf-8').read()
s2 = s2.replace('GuestProviderRegistry.authorities().take(6)', 'GuestProviderRegistry.authorities()', 1)
io.open(p2, 'w', encoding='utf-8', newline='\n').write(s2)
print('authority log widened')
