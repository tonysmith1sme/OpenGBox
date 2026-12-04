import io

p = r'E:\OpenGBox\OpenGBox-app\app\src\main\java\com\tony\opengbox\ProbeActivity.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        val launchPkg = intent?.getStringExtra("probe.launch")'''
new = '''        // 账号写路径验证（容器账号存储 + IAccountManager 接管）：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.addAccount test@example.com
        val addAccount = intent?.getStringExtra("probe.addAccount")
        if (!addAccount.isNullOrEmpty()) {
            runAddAccount(addAccount)
            return
        }
        val launchPkg = intent?.getStringExtra("probe.launch")'''
assert old in s
s = s.replace(old, new, 1)

anchor = '''    /** 把指定 APK 导入容器（供 device_verify / 手工 adb 触发）。 */'''
impl = '''    /**
     * 走一遍 `AccountManager.addAccountExplicitly`，验证容器的账号写路径是否真的落地。
     * 宿主系统没有 `com.google` 的 authenticator，正常会被系统拒绝；被容器接管后应当成功。
     */
    private fun runAddAccount(name: String) {
        Thread {
            val report = runCatching {
                val am = android.accounts.AccountManager.get(this@ProbeActivity)
                val account = android.accounts.Account(name, "com.google")
                val ok = am.addAccountExplicitly(
                    account,
                    "probe-password",
                    android.os.Bundle().apply {
                        putString("probe", "1")
                    },
                )
                val token = am.peekAuthToken(account, "oauth2:https://www.googleapis.com/auth/googleplay")
                val engine = com.tony.opengbox.core.ContainerEngine.get(this@ProbeActivity)
                val stored = engine.containerAccounts.list().map { it.name }
                "addAccountExplicitly=$ok peekToken=${token ?: "null"} containerAccounts=$stored"
            }
            com.tony.opengbox.core.engine.logger.Logger.i("probe.addAccount: $report")
            runOnUiThread { finish() }
        }.start()
    }

''' + anchor
assert anchor in s
s = s.replace(anchor, impl, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('probe.addAccount added')
