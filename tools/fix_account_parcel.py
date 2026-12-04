import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\account\AccountServiceInjector.kt'
s = io.open(p, encoding='utf-8').read()

# 1) readAccount：先读 AIDL 的 null 标记
old = '''    /** 读取 `Account` 参数（跳过 parcel 开头的接口描述符）。 */
    private fun readAccount(data: Parcel): android.accounts.Account? = runCatching {
        data.setDataPosition(0)
        data.readString()
        android.accounts.Account.CREATOR.createFromParcel(data)
    }.getOrNull()'''
new = '''    /**
     * 读取 `Account` 参数。
     *
     * AIDL 对 parcelable 参数的编码是「描述符 → writeInt(是否非空) → 内容」，
     * 少了那个 int 会把 `1` 当成 name 的长度，解析出全是乱码的账号。
     */
    private fun readAccount(data: Parcel): android.accounts.Account? = runCatching {
        data.setDataPosition(0)
        data.readString()
        if (data.readInt() == 0) return null
        android.accounts.Account.CREATOR.createFromParcel(data)
    }.getOrNull()'''
assert old in s
s = s.replace(old, new, 1)

# 2) addAccountExplicitly：重写读取顺序
old2 = '''            "addAccountExplicitly" -> {
                val account = readAccount(data)
                data.readString() // password
                val extras = runCatching { data.readBundle(javaClass.classLoader) }.getOrNull()
                val password = runCatching {
                    data.setDataPosition(0)
                    data.readString()
                    android.accounts.Account.CREATOR.createFromParcel(data)
                    data.readString()
                }.getOrNull()
                val ok = account != null && (store?.add(account, password, extras) ?: false)
                reply.writeNoException()
                reply.writeInt(if (ok) 1 else 0)
                log("account.addAccountExplicitly ${account?.name} → $ok")
                true
            }'''
new2 = '''            "addAccountExplicitly" -> {
                val account = readAccount(data)
                val password = runCatching { data.readString() }.getOrNull()
                val extras = runCatching {
                    @Suppress("DEPRECATION")
                    data.readTypedObject(android.os.Bundle.CREATOR)
                }.getOrNull()
                val ok = account != null && (store?.add(account, password, extras) ?: false)
                reply.writeNoException()
                reply.writeInt(if (ok) 1 else 0)
                log("account.addAccountExplicitly ${account?.name}/${account?.type} → $ok")
                true
            }'''
assert old2 in s
s = s.replace(old2, new2, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('account parcel reading fixed')
