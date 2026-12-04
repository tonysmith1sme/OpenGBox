import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(P, encoding='utf-8').read()

anchor = '''            }.onFailure { steps += "反检测档位：查询失败（${it.javaClass.simpleName}）" }'''
if anchor not in s:
    anchor = '''            }.onFailure { steps += "签名伪装(批量)：查询失败（${it.javaClass.simpleName}）" }'''

add = anchor + '''

            // 包/版本伪装诊断：vending 必须报"系统级且被商店更新过"的版本，而不是 microG 的 0.x
            runCatching {
                @Suppress("DEPRECATION")
                val vending = activity.packageManager.getPackageInfo("com.android.vending", 0)
                val gms = activity.packageManager.getPackageInfo("com.google.android.gms", 0)
                val flags = vending.applicationInfo?.flags ?: 0
                val isSystem =
                    (flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                val isUpdated =
                    (flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                steps += "包伪装：vending=${vending.versionName}(${vending.longVersionCode}) " +
                    "sys=$isSystem updated=$isUpdated / gms=${gms.versionName}(${gms.longVersionCode})"
            }.onFailure { steps += "包伪装：查询失败（${it.javaClass.simpleName}）" }'''
assert anchor in s
s = s.replace(anchor, add, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestActivityHost: 包伪装诊断已加入')
