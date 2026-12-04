import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(P, encoding='utf-8').read()

anchor = '''            }.onFailure { steps += "网络黑名单：自检失败（${it.javaClass.simpleName}）" }'''
add = anchor + '''

            // 路径 hide 自检：同一个目录，隐藏前后各列一次
            runCatching {
                val dir = java.io.File("/storage/emulated/0/Android/data/${activity.packageName}")
                dir.mkdirs()
                val marker = java.io.File(dir, "opengbox-hidden-test")
                marker.writeText("x")
                val listedBefore = dir.list()?.contains("opengbox-hidden-test") == true
                val added = com.tony.opengbox.core.engine.jni.NativeIo
                    .addHideName("opengbox-hidden-test")
                val listedAfter = dir.list()?.contains("opengbox-hidden-test") == true
                val stillOpenable = marker.exists()
                com.tony.opengbox.core.engine.jni.NativeIo.clearHideNames()
                marker.delete()
                steps += "路径 hide：隐藏前可见=$listedBefore 下发=$added " +
                    "隐藏后可见=$listedAfter（应为 false）文件仍可 stat=$stillOpenable"
            }.onFailure { steps += "路径 hide：自检失败（${it.javaClass.simpleName}）" }'''
assert anchor in s
s = s.replace(anchor, add, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestActivityHost: 路径 hide 自检已加入')
