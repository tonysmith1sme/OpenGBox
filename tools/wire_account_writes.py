import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\account\AccountServiceInjector.kt'
s = io.open(p, encoding='utf-8').read()

# 1) 构造参数：加入容器账号存储
old_ctor = '''    data class Result(val installed: Boolean, val note: String, val methods: Int = 0)'''
new_ctor = '''    data class Result(val installed: Boolean, val note: String, val methods: Int = 0)'''
assert old_ctor in s

# 找到类声明，追加参数
import re
m = re.search(r'class AccountServiceInjector\(([\s\S]*?)\)\s*\{', s)
assert m, '找不到类声明'
params = m.group(1)
new_params = params.rstrip()
if not new_params.endswith(','):
    new_params += ','
new_params += '''
    /** 容器自己的账号存储：登录成功后由 guest 写入，之后由本注入器读出来给它自己看。 */
    private val store: ContainerAccounts? = null,
'''
s = s[:m.start(1)] + new_params + s[m.end(1):]

# 2) 增加写方法
old_methods = '''    private val handledMethods = listOf(
        "getAccountsAsUser",
        "getAccountsForPackage",
        "getAccountsByTypeForPackage",
        "getAccounts",
    )'''
new_methods = '''    private val handledMethods = listOf(
        "getAccountsAsUser",
        "getAccountsForPackage",
        "getAccountsByTypeForPackage",
        "getAccounts",
        // 写路径：microG 登录成功后会把账号/密码/token 写进 AccountManager。
        // 宿主系统没有 com.google 的 authenticator，不接管这些方法登录就永远"落地失败"。
        "addAccountExplicitly",
        "removeAccountExplicitly",
        "setPassword",
        "getPassword",
        "setAuthToken",
        "peekAuthToken",
        "clearPassword",
        "setUserData",
        "getUserData",
        "getUserDataWithUser",
        "getAuthTokenLabel",
    )'''
assert old_methods in s
s = s.replace(old_methods, new_methods, 1)

# 3) handle 分派
old_handle = '''    private fun handle(method: String, data: Parcel, reply: Parcel?): Boolean {
        if (reply == null) return false
        val requested = requestedType(method, data)
        val all = runCatching { accountsProvider() }.getOrDefault(emptyList())
        val matched = if (requested.isNullOrEmpty()) {
            all
        } else {
            all.filter { it.type == requested }
        }
        reply.writeNoException()
        reply.writeTypedArray(matched.toTypedArray(), 0)
        log("account.$method 请求 type=${requested ?: "*"} → 返回 ${matched.size} 个")
        return true
    }'''
new_handle = '''    private fun handle(method: String, data: Parcel, reply: Parcel?): Boolean {
        if (reply == null) return false
        return when (method) {
            "addAccountExplicitly" -> {
                val account = readAccount(data)
                data.readString() // password
                val extras = runCatching { data.readBundle(javaClass.classLoader) }.getOrNull()
                val password = runCatching {
                    data.setDataPosition(0)
                    data.readString16()
                    android.accounts.Account.CREATOR.createFromParcel(data)
                    data.readString()
                }.getOrNull()
                val ok = account != null && (store?.add(account, password, extras) ?: false)
                reply.writeNoException()
                reply.writeInt(if (ok) 1 else 0)
                log("account.addAccountExplicitly ${account?.name} → $ok")
                true
            }

            "removeAccountExplicitly" -> {
                val account = readAccount(data)
                val ok = account != null && (store?.remove(account) ?: false)
                reply.writeNoException()
                reply.writeInt(if (ok) 1 else 0)
                log("account.removeAccountExplicitly ${account?.name} → $ok")
                true
            }

            "setPassword", "clearPassword" -> {
                val account = readAccount(data)
                val password = runCatching { if (method == "setPassword") data.readString() else null }.getOrNull()
                account?.let { store?.setPassword(it, password) }
                reply.writeNoException()
                true
            }

            "getPassword" -> {
                val account = readAccount(data)
                reply.writeNoException()
                reply.writeString(account?.let { store?.password(it) })
                true
            }

            "setAuthToken" -> {
                val account = readAccount(data)
                val type = runCatching { data.readString() }.getOrNull()
                val token = runCatching { data.readString() }.getOrNull()
                if (account != null && type != null) store?.setToken(account, type, token)
                reply.writeNoException()
                log("account.setAuthToken ${account?.name} type=$type len=${token?.length ?: 0}")
                true
            }

            "peekAuthToken" -> {
                val account = readAccount(data)
                val type = runCatching { data.readString() }.getOrNull()
                reply.writeNoException()
                reply.writeString(account?.let { a -> type?.let { store?.peekToken(a, it) } })
                true
            }

            "setUserData" -> {
                val account = readAccount(data)
                val key = runCatching { data.readString() }.getOrNull()
                val value = runCatching { data.readString() }.getOrNull()
                if (account != null && key != null) store?.setUserData(account, key, value)
                reply.writeNoException()
                true
            }

            "getUserData", "getUserDataWithUser" -> {
                val account = readAccount(data)
                val key = runCatching { data.readString() }.getOrNull()
                reply.writeNoException()
                reply.writeString(account?.let { a -> key?.let { store?.userData(a, it) } })
                true
            }

            "getAuthTokenLabel" -> {
                // 只是给 UI 显示用的标签，返回 tokenType 本身即可，避免 guest 阻塞等待
                reply.writeNoException()
                reply.writeString("Google")
                true
            }

            else -> {
                val requested = requestedType(method, data)
                val all = runCatching { accountsProvider() }.getOrDefault(emptyList())
                val merged = LinkedHashMap<String, android.accounts.Account>()
                all.forEach { merged["${it.name}\\u0000${it.type}"] = it }
                store?.list()?.forEach { merged["${it.name}\\u0000${it.type}"] = it }
                val matched = if (requested.isNullOrEmpty()) {
                    merged.values.toList()
                } else {
                    merged.values.filter { it.type == requested }
                }
                reply.writeNoException()
                reply.writeTypedArray(matched.toTypedArray(), 0)
                log("account.$method 请求 type=${requested ?: "*"} → 返回 ${matched.size} 个")
                true
            }
        }
    }

    /** 读取 `Account` 参数（跳过 parcel 开头的接口描述符）。 */
    private fun readAccount(data: Parcel): android.accounts.Account? = runCatching {
        data.setDataPosition(0)
        data.readString16()
        android.accounts.Account.CREATOR.createFromParcel(data)
    }.getOrNull()'''
assert old_handle in s
s = s.replace(old_handle, new_handle, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('AccountServiceInjector extended')
