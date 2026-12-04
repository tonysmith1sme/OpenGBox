import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(P, encoding='utf-8').read()

anchor = '''            }.onFailure { steps += "签名伪装：查询失败（${it.javaClass.simpleName}）" }'''
add = anchor + '''

            // 批量查询路径也要验：getInstalledPackages 是应用最常用来"扫全部包签名"的入口
            runCatching {
                @Suppress("DEPRECATION")
                val list = activity.packageManager.getInstalledPackages(
                    android.content.pm.PackageManager.GET_SIGNATURES,
                )
                fun sha1(sig: android.content.pm.Signature?): String? = sig?.let {
                    java.security.MessageDigest.getInstance("SHA-1")
                        .digest(it.toByteArray())
                        .joinToString("") { b -> "%02x".format(b) }
                }
                val gms = list.firstOrNull { it.packageName == "com.google.android.gms" }
                val vending = list.firstOrNull { it.packageName == "com.android.vending" }
                steps += "签名伪装(批量)：共 ${list?.size ?: 0} 个包 " +
                    "gms=${gms?.let { sha1(it.signatures?.firstOrNull()) } ?: "不在列表"} " +
                    "vending=${vending?.let { sha1(it.signatures?.firstOrNull()) } ?: "不在列表"}"
            }.onFailure { steps += "签名伪装(批量)：查询失败（${it.javaClass.simpleName}）" }'''
assert anchor in s
s = s.replace(anchor, add, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestActivityHost: 批量诊断已加入')
