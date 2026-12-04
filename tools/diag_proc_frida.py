import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(P, encoding='utf-8').read()

anchor = '''            }.onFailure { steps += "路径 hide：自检失败（${it.javaClass.simpleName}）" }'''
add = anchor + '''

            // /proc 伪造自检：cmdline 真实值是宿主进程名，伪装后应是 guest 包名
            runCatching {
                fun readCmdline(): String {
                    val bytes = java.io.File("/proc/self/cmdline").readBytes()
                    val end = bytes.indexOf(0.toByte()).let { if (it < 0) bytes.size else it }
                    return String(bytes, 0, end)
                }
                val before = readCmdline()
                val beforeName = java.lang.Process.myName() ?: ""
                val set = com.tony.opengbox.core.engine.jni.NativeIo
                    .setFakeCmdline(activity.packageName)
                val after = readCmdline()
                steps += "proc 伪造：cmdline 伪装前='$before'（真实进程名='$beforeName'）" +
                    " 下发=$set 伪装后='$after'"
                steps += "frida 隐藏：开关=${com.tony.opengbox.core.engine.jni.NativeIo.isFridaHide()}"
            }.onFailure { steps += "proc 伪造：自检失败（${it.javaClass.simpleName}）" }'''
assert anchor in s
s = s.replace(anchor, add, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestActivityHost: proc/frida 自检已加入')
