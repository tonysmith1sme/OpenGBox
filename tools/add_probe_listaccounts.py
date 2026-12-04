import io

p = r'E:\OpenGBox\OpenGBox-app\app\src\main\java\com\tony\opengbox\ProbeActivity.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        val addAccount = intent?.getStringExtra("probe.addAccount")
        if (!addAccount.isNullOrEmpty()) {
            runAddAccount(addAccount)
            return
        }'''
new = '''        val addAccount = intent?.getStringExtra("probe.addAccount")
        if (!addAccount.isNullOrEmpty()) {
            runAddAccount(addAccount)
            return
        }
        // 账号读路径闭环验证：
        //   adb shell am start -n com.tony.opengbox/.ProbeActivity --es probe.listAccounts 1
        if (intent?.getStringExtra("probe.listAccounts") != null) {
            runListAccounts()
            return
        }'''
assert old in s
s = s.replace(old, new, 1)

anchor = '''    /** 把指定 APK 导入容器（供 device_verify / 手工 adb 触发）。 */'''
impl = '''    /**
     * 验证账号"读"路径：先写一个账号 + token，再用 `AccountManager` 读回来。
     * 这一步通，说明 microG 判断"已登录"的依据（`getAccountsByType`）在容器里成立。
     */
    private fun runListAccounts() {
        Thread {
            val report = runCatching {
                com.tony.opengbox.core.ContainerEngine.get(this@ProbeActivity).installFrameworkHooks()
                val am = android.accounts.AccountManager.get(this@ProbeActivity)
                val account = android.accounts.Account("readback@example.com", "com.google")
                val added = am.addAccountExplicitly(account, "pw", null)
                val tokenType = "oauth2:https://www.googleapis.com/auth/googleplay"
                val tokenSet = runCatching { am.setAuthToken(account, tokenType, "probe-token-123") }.isSuccess
                val byType = am.getAccountsByType("com.google").map { it.name }
                val all = am.getAccounts().map { it.name }
                val peeked = runCatching { am.peekAuthToken(account, tokenType) }.getOrNull()
                "added=$added tokenSet=$tokenSet byType=$byType all=$all peek=$peeked"
            }
            com.tony.opengbox.core.engine.logger.Logger.i("probe.listAccounts: $report")
            runOnUiThread { finish() }
        }.start()
    }

''' + anchor
assert anchor in s
s = s.replace(anchor, impl, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('probe.listAccounts added')
