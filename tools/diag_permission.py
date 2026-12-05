import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(P, encoding='utf-8').read()

anchor = '''            }.onFailure { steps += "proc 伪造：自检失败（${it.javaClass.simpleName}）" }'''
add = anchor + '''

            // 权限应答自检：容器内应当一律授予（短信/通话类透传宿主）
            runCatching {
                @Suppress("DEPRECATION")
                val perms = listOf(
                    "android.permission.CAMERA",
                    "android.permission.ACCESS_FINE_LOCATION",
                    "android.permission.POST_NOTIFICATIONS",
                    "android.permission.READ_CONTACTS",
                    "android.permission.READ_EXTERNAL_STORAGE",
                    "android.permission.RECORD_AUDIO",
                    "android.permission.SEND_SMS",
                )
                val line = perms.joinToString(" ") { p ->
                    val ok = activity.checkSelfPermission(p) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    val short = p.substringAfterLast('.')
                    "$short=${if (ok) "Y" else "N"}"
                }
                steps += "权限应答：$line"
            }.onFailure { steps += "权限应答：自检失败（${it.javaClass.simpleName}）" }'''
assert anchor in s
s = s.replace(anchor, add, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestActivityHost: 权限应答自检已加入')
