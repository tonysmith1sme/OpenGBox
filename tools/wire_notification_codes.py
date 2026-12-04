import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\systemservice\NotificationBridge.kt'
s = io.open(P, encoding='utf-8').read()

# 1) 增加 code 表
old = '''    /** notification 服务上需要接管的方法（code 在运行期从 Stub 常量读取）。 */'''
new = '''    /**
     * 从设备 framework.jar 反解出来的真实 transaction code（Android 15 / API 35）。
     *
     * 为什么需要硬编码：Android 14+ 的 AIDL 把 `TRANSACTION_*` 常量**内联**进
     * onTransact/Proxy 并删掉静态字段，反射读不到；Android 15 上连
     * `getTransactionName()` 也一并不可用，反查同样落空（实测）。
     *
     * 数据来源：`framework.jar` → `classes.dex` →
     * `INotificationManager$Stub.getDefaultTransactionName()` 的
     * packed-switch 键与 const-string 顺序。注意 dex 里这串字符串是**逆序**存的，
     * 反转后与 AOSP `INotificationManager.aidl` 的声明顺序完全一致：
     *
     * ```
     * 1 cancelAllNotifications   2 clearData        3 enqueueTextToast
     * 4 enqueueToast             5 cancelToast      6 finishToken
     * 7 enqueueNotificationWithTag                   8 cancelNotificationWithTag
     * ```
     *
     * 版本不匹配时最多是"没接管"，不会应答错包 —— 只拦表里列出的 code。
     */
    private val knownCodes = mapOf(
        3 to "enqueueTextToast",
        4 to "enqueueToast",
        5 to "cancelToast",
        7 to "enqueueNotificationWithTag",
        8 to "cancelNotificationWithTag",
    )

    /** notification 服务上需要接管的方法（code 在运行期从 Stub 常量读取）。 */'''
assert old in s
s = s.replace(old, new, 1)

# 2) 反查之后加表回退
old2 = '''        if (codes.isEmpty()) return Result(false, "未读到 TRANSACTION_* 常量，反查也未命中")'''
new2 = '''        if (codes.isEmpty()) {
            // 常量没了、getTransactionName 也没了：退回反解出来的 code 表
            knownCodes.forEach { (code, name) ->
                if (name in handled) codes[code] = name
            }
            if (codes.isNotEmpty()) {
                log("notify: TRANSACTION 常量已内联，改用 code 表（${codes.size} 项）")
            }
        }
        if (codes.isEmpty()) return Result(false, "未读到 TRANSACTION_* 常量，反查与 code 表均未命中")'''
assert old2 in s
s = s.replace(old2, new2, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('NotificationBridge: code 表回退已加入')
