import io

# ---------- 1) ApkInspector：优先用 manifest 解析出的 MAIN/LAUNCHER ----------
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\installer\ApkInspector.kt'
s = io.open(p, encoding='utf-8').read()
old = 'launchComponent = pickLaunchComponent(pi.activities, pi.packageName),'
new = ('launchComponent = ManifestLauncher.resolve(apk).component\n'
       '                    ?: pickLaunchComponent(pi.activities, pi.packageName),')
assert old in s, 'ApkInspector 未找到 launchComponent 行'
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('ApkInspector patched')

# ---------- 2) GuestActivityHost：启动时实时解析，不信注册表里的旧值 ----------
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(p, encoding='utf-8').read()
old = '''        val component = componentOverride?.takeIf { it.isNotBlank() }
            ?: app.launchComponent
            ?: return fail("该 APK 没有可启动的 Activity")'''
new = '''        // 启动组件优先实时解析 manifest 里的 MAIN+LAUNCHER：
        // 注册表里的 launchComponent 是安装时用启发式算的，microG Services 那类
        // 用 activity-alias 声明入口的 APK 会算错（曾经落到 PlacePickerActivity）。
        val resolved = com.tony.opengbox.core.installer.ManifestLauncher.resolve(apk)
        val component = componentOverride?.takeIf { it.isNotBlank() }
            ?: resolved.component
            ?: app.launchComponent
            ?: return fail("该 APK 没有可启动的 Activity")
        logLine("启动组件：$component（${resolved.note}）")'''
assert old in s, 'GuestActivityHost 未找到 component 解析块'
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestActivityHost patched')
