import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\account\AccountServiceInjector.kt'
s = io.open(p, encoding='utf-8').read()

old = '''    /**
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

new = '''    /**
     * 读取 `Account` 参数。
     *
     * AIDL 的 parcelable 参数编码是「描述符 → [可能有一个额外 int] → 非空标记 → name → type」。
     * 实测 API 35 上描述符后面多了 4 字节（interface-token 的附加标记），
     * 少算或多算这一格都会把整数当成长度，解出乱码账号。
     * 因此这里按候选偏移逐个试探，用「name 非空且 type 像包名」来验收。
     */
    private fun readAccount(data: Parcel): android.accounts.Account? {
        for (skip in intArrayOf(1, 0, 2)) {
            val candidate = runCatching {
                data.setDataPosition(0)
                data.readString()
                repeat(skip) { data.readInt() }
                if (data.readInt() == 0) return null
                val account = android.accounts.Account.CREATOR.createFromParcel(data)
                require(account.name.isNotEmpty()) { "name 为空" }
                require(account.type.isNotEmpty() && !account.type[0].isDigit()) { "type 非法" }
                account
            }.getOrNull()
            if (candidate != null) return candidate
        }
        return null
    }'''
assert old in s, 'readAccount 未找到'
s = s.replace(old, new, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('readAccount probes offsets')
