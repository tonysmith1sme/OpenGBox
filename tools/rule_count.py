import io

# ---------- 1) applyRules 返回成功下发的条数 ----------
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\jni\NativeIo.kt'
s = io.open(P, encoding='utf-8').read()

old = '''    fun applyRules('''
assert old in s
s = s.replace(old, '''    fun applyRules(''', 1)

s = s.replace('''        hostExternalDir: String,
    ): Boolean {
        if (ensureLoaded() != Status.LOADED) return false''',
              '''        hostExternalDir: String,
    ): Int {
        if (ensureLoaded() != Status.LOADED) return 0''', 1)

s = s.replace('''        if (rules.isEmpty()) return false''',
              '''        if (rules.isEmpty()) return 0''', 1)

s = s.replace('''        runCatching { nativeClearRules(app.packageName) }
        var ok = true
        rules.forEach { rule ->
            ok = runCatching { nativeAddRule(app.packageName, rule.guest, rule.host) }.getOrDefault(false) && ok
        }
        return ok''',
              '''        runCatching { nativeClearRules(app.packageName) }
        var applied = 0
        rules.forEach { rule ->
            if (runCatching { nativeAddRule(app.packageName, rule.guest, rule.host) }.getOrDefault(false)) {
                applied++
            }
        }
        return applied''', 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('NativeIo.applyRules 改为返回条数')

# ---------- 2) 调用方日志 ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\client\GuestAppInstance.kt'
s2 = io.open(P2, encoding='utf-8').read()
s2 = s2.replace('''            log("IO 规则下发：${if (applied) "成功" else "失败"}")''',
                '''            log(
                if (applied > 0) {
                    "IO 规则下发：成功（$applied 条前缀：私有目录 /data/user/N + 外部存储 data|obb|media + sdcard 别名）"
                } else {
                    "IO 规则下发：失败"
                },
            )''', 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('GuestAppInstance 日志已更新')
