import io, re

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\account\AccountServiceInjector.kt'
s = io.open(p, encoding='utf-8').read()

# 1) 把 handle() 整体换成基于字符串参数列表的版本
start = s.index('    private fun handle(method: String, data: Parcel, reply: Parcel?): Boolean {')
end_marker = '''    /**
     * 读取 `Account` 参数。'''
end = s.index(end_marker)
new_handle = '''    /**
     * 取出 parcel 里描述符之后的全部字符串参数。
     *
     * 不走 `setDataPosition` + `readXxx` 的原因：API 35 的 interface token 后面
     * 多出 4 字节标记，固定偏移会错位（实测把描述符本身当成账号名）。
     * `AidlParcel.strings16` 扫出来的是真实字符串序列，顺序与 AIDL 参数一致：
     * 描述符 → Account.name → Account.type → 其余参数。
     */
    private fun stringArgs(data: Parcel): List<String> {
        val bytes = runCatching { data.marshall() }.getOrNull() ?: return emptyList()
        val strings = AidlParcel.strings16(bytes).map { it.value }
        val at = strings.indexOfFirst { it == DESCRIPTOR }
        return if (at >= 0) strings.drop(at + 1) else strings
    }

    private fun accountOf(args: List<String>): android.accounts.Account? {
        val name = args.getOrNull(0) ?: return null
        val type = args.getOrNull(1) ?: return null
        if (name.isEmpty() || type.isEmpty()) return null
        if (name == DESCRIPTOR) return null
        return android.accounts.Account(name, type)
    }

    private fun handle(method: String, data: Parcel, reply: Parcel?): Boolean {
        if (reply == null) return false
        val args = stringArgs(data)
        val account = accountOf(args)
        return when (method) {
            "addAccountExplicitly" -> {
                val password = args.getOrNull(2)
                val ok = account != null && (store?.add(account, password, null) ?: false)
                reply.writeNoException()
                reply.writeInt(if (ok) 1 else 0)
                log("account.addAccountExplicitly ${account?.name}/${account?.type} → $ok")
                true
            }

            "removeAccountExplicitly" -> {
                val ok = account != null && (store?.remove(account) ?: false)
                reply.writeNoException()
                reply.writeInt(if (ok) 1 else 0)
                log("account.removeAccountExplicitly ${account?.name} → $ok")
                true
            }

            "setPassword" -> {
                if (account != null) store?.setPassword(account, args.getOrNull(2))
                reply.writeNoException()
                true
            }

            "clearPassword" -> {
                if (account != null) store?.setPassword(account, null)
                reply.writeNoException()
                true
            }

            "getPassword" -> {
                reply.writeNoException()
                reply.writeString(account?.let { store?.password(it) })
                true
            }

            "setAuthToken" -> {
                val type = args.getOrNull(2)
                val token = args.getOrNull(3)
                if (account != null && type != null) store?.setToken(account, type, token)
                reply.writeNoException()
                log("account.setAuthToken ${account?.name} type=$type len=${token?.length ?: 0}")
                true
            }

            "peekAuthToken" -> {
                val type = args.getOrNull(2)
                reply.writeNoException()
                reply.writeString(account?.let { a -> type?.let { store?.peekToken(a, it) } })
                true
            }

            "setUserData" -> {
                val key = args.getOrNull(2)
                val value = args.getOrNull(3)
                if (account != null && key != null) store?.setUserData(account, key, value)
                reply.writeNoException()
                true
            }

            "getUserData", "getUserDataWithUser" -> {
                val key = args.getOrNull(2)
                reply.writeNoException()
                reply.writeString(account?.let { a -> key?.let { store?.userData(a, it) } })
                true
            }

            "getAuthTokenLabel" -> {
                reply.writeNoException()
                reply.writeString("Google")
                true
            }

            else -> {
                val requested = AccountQuery.pickType(args, method)
                val merged = LinkedHashMap<String, android.accounts.Account>()
                runCatching { accountsProvider() }.getOrDefault(emptyList()).forEach {
                    merged["${it.name}\\u0000${it.type}"] = it
                }
                store?.list()?.forEach { merged["${it.name}\\u0000${it.type}"] = it }
                val matched = if (requested.isNullOrEmpty()) {
                    merged.values.toList()
                } else {
                    merged.values.filter { it.type == requested }
                }
                reply.writeNoException()
                reply.writeTypedArray(matched.toTypedArray(), 0)
                log("account.$method type=${requested ?: "*"} → ${matched.size} 个")
                true
            }
        }
    }

'''
s = s[:start] + new_handle + s[end:]

# 2) 删掉老的 readAccount（偏移试探版）
old_read_start = s.index('''    /**
     * 读取 `Account` 参数。''')
old_read_end = s.index('    private fun requestedType(method: String, data: Parcel): String? {')
s = s[:old_read_start] + s[old_read_end:]

# 3) requestedType 不再需要（用 args 直接算），保留但改成复用 stringArgs
s = s.replace('''    private fun requestedType(method: String, data: Parcel): String? {
        val bytes = runCatching { data.marshall() }.getOrNull() ?: return null
        // strings16 的第 0 项是接口描述符
        val strings = AidlParcel.strings16(bytes).map { it.value }
        return AccountQuery.pickType(strings, method)
    }''', '''    private fun requestedType(method: String, data: Parcel): String? =
        AccountQuery.pickType(stringArgs(data), method)''', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('handle rewritten on string args')
