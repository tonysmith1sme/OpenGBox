import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\context\GuestContext.kt'
s = io.open(p, encoding='utf-8').read()

# 在 getPackageManager 之后插入 getSystemService 覆写
old = '''    override fun getPackageManager(): PackageManager = packageManagerOverride ?: baseContext.packageManager'''
new = '''    override fun getPackageManager(): PackageManager = packageManagerOverride ?: baseContext.packageManager

    /**
     * Toast 的窗口请求必须被吞掉（见 [SilentToastWindowManager]）。
     *
     * 只对 `ToastPresenter` 的调用链生效：其它代码取 `WINDOW_SERVICE` 时仍拿到真实实例，
     * Dialog / PopupWindow / 输入法不受影响。
     */
    override fun getSystemService(name: String): Any? {
        val service = super.getSystemService(name)
        if (name == android.content.Context.WINDOW_SERVICE &&
            service is android.view.WindowManager &&
            isToastPresenterCaller()
        ) {
            return SilentToastWindowManager(service)
        }
        return service
    }'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestContext.getSystemService patched')

# NotificationBridge：补上 Android 12+ 的 enqueueTextToast 名称（将来 code 可读时生效）
p2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\systemservice\NotificationBridge.kt'
s2 = io.open(p2, encoding='utf-8').read()
old2 = '''        "enqueueToast",
        "cancelToast",'''
new2 = '''        "enqueueToast",
        "enqueueTextToast",
        "cancelToast",'''
assert old2 in s2
s2 = s2.replace(old2, new2, 1)
s2 = s2.replace('''            "enqueueToast", "cancelToast" -> {''',
                '''            "enqueueToast", "enqueueTextToast", "cancelToast" -> {''', 1)
io.open(p2, 'w', encoding='utf-8', newline='\n').write(s2)
print('NotificationBridge enqueueTextToast added')
