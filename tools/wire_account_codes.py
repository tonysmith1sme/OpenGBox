import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\account\AccountServiceInjector.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        val codes = LinkedHashMap<Int, String>()
        handledMethods.forEach { name ->
            HiddenApi.getStaticInt(stub, "TRANSACTION_$name")?.let { codes[it] = name }
        }
        if (codes.isEmpty()) return Result(false, "未读到任何 TRANSACTION_* 常量")'''
new = '''        val codes = LinkedHashMap<Int, String>()
        handledMethods.forEach { name ->
            HiddenApi.getStaticInt(stub, "TRANSACTION_$name")?.let { codes[it] = name }
        }
        if (codes.isEmpty()) {
            // Android 14+ 的 AIDL 生成代码把 TRANSACTION_* 常量内联进 onTransact/Proxy，
            // 静态字段被删掉，反射一律读不到（本项目的 NotificationBridge 也栽在这里）。
            // 这张表是从设备的 framework.jar 里 `IAccountManager$Stub.getTransactionName()`
            // 反编译出来的真实 code，版本不匹配时最多是"没接管"，不会应答错包。
            knownCodes.forEach { (code, name) ->
                if (name in handledMethods) codes[code] = name
            }
            if (codes.isNotEmpty()) {
                log("account: TRANSACTION 常量已内联，改用 code 表（${codes.size} 项）")
            }
        }
        if (codes.isEmpty()) return Result(false, "未读到任何 TRANSACTION_* 常量")'''
assert old in s
s = s.replace(old, new, 1)

anchor = '''    fun install(): Result {'''
known = '''    /**
     * `IAccountManager` 的 transaction code（取自设备 framework.jar 中
     * `IAccountManager$Stub.getTransactionName(int)` 的反编译结果，API 35）。
     *
     * 只保留本类真正实现了应答的方法；`getAuthToken` / `getAccountsByFeatures`
     * 需要和 Authenticator 交互，暂不接管（让它转发给系统，失败也好过我们回错包）。
     */
    private val knownCodes = linkedMapOf(
        1 to "getPassword",
        2 to "getUserData",
        4 to "getAccountsForPackage",
        5 to "getAccountsByTypeForPackage",
        6 to "getAccountsAsUser",
        10 to "addAccountExplicitly",
        12 to "removeAccountExplicitly",
        15 to "peekAuthToken",
        16 to "setAuthToken",
        17 to "setPassword",
        18 to "clearPassword",
        19 to "setUserData",
        28 to "getAuthTokenLabel",
    )

''' + anchor
assert anchor in s
s = s.replace(anchor, known, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('account code table wired')
