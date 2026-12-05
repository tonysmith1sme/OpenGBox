import io

# ---------- 1) GuestContext：权限应答 ----------
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\context\GuestContext.kt'
s = io.open(P, encoding='utf-8').read()

anchor = '''    override fun getApplicationContext(): Context = this'''
add = '''    override fun getApplicationContext(): Context = this

    // ---- 运行时权限应答（见 PermissionPolicy）----
    // 不覆盖的话 guest 拿到的是宿主的授权状态：宿主没申请过的权限一律 DENIED，
    // 相机/定位/通知/联系人在容器里就都用不了。

    override fun checkPermission(permission: String, pid: Int, uid: Int): Int =
        PermissionPolicy.check(permission, baseContext)

    override fun checkCallingPermission(permission: String): Int =
        PermissionPolicy.check(permission, baseContext)

    override fun checkCallingOrSelfPermission(permission: String): Int =
        PermissionPolicy.check(permission, baseContext)

    override fun checkSelfPermission(permission: String): Int =
        PermissionPolicy.check(permission, baseContext)

    override fun enforcePermission(permission: String, pid: Int, uid: Int) {
        if (PermissionPolicy.check(permission, baseContext) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("Permission $permission denied in container")
        }
    }

    override fun enforceCallingPermission(permission: String, message: String?) {
        if (PermissionPolicy.check(permission, baseContext) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException(message ?: "Permission $permission denied in container")
        }
    }

    override fun enforceCallingOrSelfPermission(permission: String, message: String?) {
        if (PermissionPolicy.check(permission, baseContext) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException(message ?: "Permission $permission denied in container")
        }
    }'''
assert anchor in s
s = s.replace(anchor, add, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestContext: 权限应答已覆盖')

# ---------- 2) GuestActivityHost：配置变更转发 ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s2 = io.open(P2, encoding='utf-8').read()

anchor2 = '''    /** 把新 Intent 交给 guest 的 `onNewIntent`（launchMode 复用路径）。 */'''
add2 = '''    /**
     * 把配置变更（横竖屏、密度、语言…）交给 guest 的 `onConfigurationChanged`。
     *
     * 之前 ProxyActivity 没有声明 `configChanges`，转屏会重建 Activity，
     * guest 页面整体重置；现在由宿主接住配置变更再转发给 guest。
     */
    fun dispatchConfigurationChanged(newConfig: android.content.res.Configuration): Boolean {
        val activity = guest ?: return false
        return runCatching {
            activity.onConfigurationChanged(newConfig)
            // guest 的视图树也要重新测量，否则会沿用旧尺寸
            activity.window?.decorView?.requestLayout()
            logLine("onConfigurationChanged(orientation=${newConfig.orientation})")
            true
        }.onFailure { logLine("onConfigurationChanged 失败：${it.javaClass.simpleName}") }
            .getOrDefault(false)
    }

''' + anchor2
assert anchor2 in s2
s2 = s2.replace(anchor2, add2, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('GuestActivityHost: 配置变更转发已加入')

# ---------- 3) ProxyActivity：override onConfigurationChanged ----------
P3 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\proxy\ProxyActivity.kt'
s3 = io.open(P3, encoding='utf-8').read()

anchor3 = '''    /** 系统回调 → guest 的 onNewIntent（launchMode 复用时走这里）。 */'''
add3 = '''    /**
     * 配置变更（横竖屏 / 密度 / 语言）转发给 guest。
     *
     * 配合 manifest 上的 `android:configChanges`：不加这两半的话，转屏会重建本页，
     * guest 的页面状态、滚动位置、播放进度全部丢失。
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val host = guestHost ?: return
        runCatching { host.dispatchConfigurationChanged(newConfig) }
            .onFailure { Logger.w("配置变更分发失败：${it.message}") }
    }

''' + anchor3
assert anchor3 in s3
s3 = s3.replace(anchor3, add3, 1)
io.open(P3, 'w', encoding='utf-8', newline='\n').write(s3)
print('ProxyActivity: onConfigurationChanged 已转发')

# ---------- 4) manifest：ProxyActivity 接住配置变更 ----------
P4 = r'E:\OpenGBox\OpenGBox-app\app\src\main\AndroidManifest.xml'
s4 = io.open(P4, encoding='utf-8').read()
old4 = '''            android:name="com.tony.opengbox.core.engine.proxy.ProxyActivity"
            android:exported="true"
            android:theme="@style/Theme.OpenGBox" />'''
new4 = '''            android:name="com.tony.opengbox.core.engine.proxy.ProxyActivity"
            android:exported="true"
            android:theme="@style/Theme.OpenGBox"
            android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboardHidden|density|uiMode|navigation" />'''
assert old4 in s4
s4 = s4.replace(old4, new4, 1)
io.open(P4, 'w', encoding='utf-8', newline='\n').write(s4)
print('AndroidManifest: ProxyActivity 增加 configChanges')
