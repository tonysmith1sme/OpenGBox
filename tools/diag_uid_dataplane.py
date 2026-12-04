import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(P, encoding='utf-8').read()

anchor = '''            val launchesBefore = com.tony.opengbox.core.engine.proxy.ContainerLaunchSignal.snapshot()'''
diag = '''            // uid 数据面：guest 通过 PackageManager 看到的 uid 必须是伪造值，
            // 否则应用一比对就知道自己和宿主同 uid（多开最典型的特征）。
            runCatching {
                val info = activity.packageManager.getApplicationInfo(activity.packageName, 0)
                steps += "uid 数据面：getApplicationInfo().uid=${info.uid}" +
                    "（进程真实 uid=${android.os.Process.myUid()}）"
            }.onFailure { steps += "uid 数据面：查询失败（${it.javaClass.simpleName}）" }

''' + anchor
assert anchor in s, 'launchesBefore 锚点未找到'
s = s.replace(anchor, diag, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('uid 数据面诊断已加入 GuestActivityHost')
