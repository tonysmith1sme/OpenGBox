import io

# 1) ContainerEngine：创建 store 并注入
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\ContainerEngine.kt'
s = io.open(p, encoding='utf-8').read()

old = '''    val accounts by lazy { com.tony.opengbox.core.account.AccountBridge(appContext) }'''
new = '''    val accounts by lazy { com.tony.opengbox.core.account.AccountBridge(appContext) }

    /** 容器自己的账号存储（登录成功后 guest 写进来，读路径也由它应答）。 */
    val containerAccounts by lazy { com.tony.opengbox.core.account.ContainerAccounts(appContext) }'''
assert old in s
s = s.replace(old, new, 1)

old2 = '''            accountsProvider = {
                accounts.accounts().map { android.accounts.Account(it.name, it.type) }
            },'''
new2 = '''            accountsProvider = {
                accounts.accounts().map { android.accounts.Account(it.name, it.type) }
            },
            store = containerAccounts,'''
assert old2 in s
s = s.replace(old2, new2, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('ContainerEngine wires ContainerAccounts')

# 2) AccountBridge：账号列表合并容器账号
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\account\AccountBridge.kt'
s = io.open(p, encoding='utf-8').read()

old3 = '''    fun accounts(): List<GoogleAccount> {
        if (!hasPermission()) return emptyList()
        return runCatching {
            manager?.getAccountsByType(GOOGLE_ACCOUNT_TYPE)
                ?.map { GoogleAccount(it.name, it.type) }
                .orEmpty()
        }.getOrDefault(emptyList())
    }'''
new3 = '''    fun accounts(): List<GoogleAccount> {
        // 容器里登录成功的账号优先（它们存在容器存储里），宿主账号作为补充
        val merged = LinkedHashMap<String, GoogleAccount>()
        runCatching {
            ContainerAccounts(context).list().forEach { merged["${it.name}|${it.type}"] = GoogleAccount(it.name, it.type) }
        }
        if (hasPermission()) {
            runCatching {
                manager?.getAccountsByType(GOOGLE_ACCOUNT_TYPE)
                    ?.forEach { merged["${it.name}|${it.type}"] = GoogleAccount(it.name, it.type) }
            }
        }
        return merged.values.toList()
    }'''
assert old3 in s
s = s.replace(old3, new3, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('AccountBridge merges container accounts')
