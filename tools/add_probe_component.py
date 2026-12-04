import io

p = r'E:\OpenGBox\OpenGBox-app\app\src\main\java\com\tony\opengbox\ProbeActivity.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        val launchPkg = intent?.getStringExtra("probe.launch")
        if (!launchPkg.isNullOrEmpty()) {
            runGuestLaunch(launchPkg)
            return
        }'''
new = '''        val launchPkg = intent?.getStringExtra("probe.launch")
        if (!launchPkg.isNullOrEmpty()) {
            val component = intent?.getStringExtra("probe.component")
            runGuestLaunch(launchPkg, component)
            return
        }'''
assert old in s
s = s.replace(old, new, 1)

old2 = '''    /** 按包名启动容器内的应用（等价于首页点图标）。 */
    private fun runGuestLaunch(pkg: String) {
        val engine = com.tony.opengbox.core.ContainerEngine.get(this)
        val app = engine.registry.find(pkg)
        if (app == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("probe.launch: 容器里没有 $pkg")
            finish()
            return
        }
        val r = runCatching { engine.runtime.launch(app) }
        com.tony.opengbox.core.engine.logger.Logger.i("probe.launch: ${app.packageName} → $r")
        finish()
    }'''
new2 = '''    /**
     * 按包名启动容器内的应用（等价于首页点图标）。
     *
     * `probe.component` 可指定具体 Activity（ADB 无法模拟 guest 内部的点击时很有用）：
     * ```
     * adb shell am start -n com.tony.opengbox/.ProbeActivity \\
     *   --es probe.launch com.google.android.gms \\
     *   --es probe.component org.microg.gms.auth.login.LoginActivity
     * ```
     */
    private fun runGuestLaunch(pkg: String, component: String? = null) {
        val engine = com.tony.opengbox.core.ContainerEngine.get(this)
        val app = engine.registry.find(pkg)
        if (app == null) {
            com.tony.opengbox.core.engine.logger.Logger.i("probe.launch: 容器里没有 $pkg")
            finish()
            return
        }
        if (!component.isNullOrEmpty()) {
            // 直接构造一次"容器内跳转"：与 AmHook 路由后交给 ProxyActivity 的形态一致
            val intent = Intent(this, com.tony.opengbox.core.engine.proxy.ProxyActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_PACKAGE, pkg)
                putExtra(com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_COMPONENT, component)
            }
            val r = runCatching { startActivity(intent) }
            com.tony.opengbox.core.engine.logger.Logger.i("probe.launch: $pkg/$component → $r")
            finish()
            return
        }
        val r = runCatching { engine.runtime.launch(app) }
        com.tony.opengbox.core.engine.logger.Logger.i("probe.launch: ${app.packageName} → $r")
        finish()
    }'''
assert old2 in s
s = s.replace(old2, new2, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('probe.component support added')
