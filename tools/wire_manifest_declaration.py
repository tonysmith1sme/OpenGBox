import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\installer\ManifestLauncher.kt'
s = io.open(P, encoding='utf-8').read()

# 1) Result 增加 declaration
old = '''    data class Result(
        /** 可直接启动的组件（`包名/类名`）；alias 已换成 targetActivity。 */
        val component: String?,
        /** alias 原始声明的 targetActivity（没有 alias 时为 null）。 */
        val targetActivity: String?,
        val note: String,
    )'''
new = '''    data class Result(
        /** 可直接启动的组件（`包名/类名`）；alias 已换成 targetActivity。 */
        val component: String?,
        /** alias 原始声明的 targetActivity（没有 alias 时为 null）。 */
        val targetActivity: String?,
        val note: String,
        /** manifest 里的签名伪装声明（没有声明时为 null）。 */
        val declaration: SignatureDeclaration? = null,
    )

    /**
     * guest APK 自带的「假签名」声明。
     *
     * 这是容器侧的通用协议：应用声明
     * `android.permission.FAKE_PACKAGE_SIGNATURE` 权限，并在 `<meta-data>` 里给出
     * 一张证书（DER 的 hex 或 base64），容器就把它当作该包的对外签名。
     *
     * 好处是不必把包名写死进伪装表 —— 任何自带证书的应用都能自己指定。
     */
    data class SignatureDeclaration(
        val requestsFakeSignature: Boolean,
        /** 解析出的证书 DER；没有或格式不对时为 null。 */
        val certificate: ByteArray?,
        /** 命中的 meta-data 名，便于诊断。 */
        val metaKey: String?,
    ) {
        // ByteArray 在 data class 里要手写 equals/hashCode，否则比较的是引用
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is SignatureDeclaration) return false
            return requestsFakeSignature == other.requestsFakeSignature &&
                metaKey == other.metaKey &&
                (certificate?.contentEquals(other.certificate ?: ByteArray(0))
                    ?: (other.certificate == null))
        }

        override fun hashCode(): Int =
            (certificate?.contentHashCode() ?: 0) * 31 + requestsFakeSignature.hashCode()
    }'''
assert old in s
s = s.replace(old, new, 1)

# 2) 解析循环里收集 uses-permission 与 meta-data
old2 = '''                            "manifest" -> pkgName = attrs["package"]'''
new2 = '''                            "manifest" -> pkgName = attrs["package"]

                            "uses-permission", "uses-permission-sdk-23" -> {
                                if (attrs["name"] == FAKE_SIGNATURE_PERMISSION) {
                                    requestsFakeSignature = true
                                }
                            }

                            "meta-data" -> {
                                val key = attrs["name"]
                                val value = attrs["value"]
                                if (key != null && value != null) {
                                    metaData[key] = value
                                }
                            }'''
assert old2 in s
s = s.replace(old2, new2, 1)

# 3) 在 parse 的函数体开头声明收集变量
old3 = '''        var off = 8
        var strings = emptyArray<String>()
        var pkgName: String? = null'''
new3 = '''        var off = 8
        var strings = emptyArray<String>()
        var pkgName: String? = null
        var requestsFakeSignature = false
        val metaData = LinkedHashMap<String, String>()'''
assert old3 in s
s = s.replace(old3, new3, 1)

# 4) 返回 Result 时带上 declaration
old4 = '''        return Result(component, aliasTarget, note)'''
new4 = '''        return Result(
            component = component,
            targetActivity = aliasTarget,
            note = note,
            declaration = buildDeclaration(requestsFakeSignature, metaData),
        )'''
assert old4 in s
s = s.replace(old4, new4, 1)

# 5) 加常量与 buildDeclaration
anchor = '''    private const val RES_STRING_POOL = 0x0001'''
add = '''    /** 应用用它声明「我想伪装签名」（与 microG / GBox 用的是同一个权限名）。 */
    const val FAKE_SIGNATURE_PERMISSION = "android.permission.FAKE_PACKAGE_SIGNATURE"

    /** 支持的 meta-data 名（按优先级）。GBox 用的是混淆名，这里用自己的协议名。 */
    private val FAKE_SIGNATURE_KEYS = listOf(
        "org.opengbox.fake.signature",
        "opengbox.fake.signature",
        "fake-signature",
    )

    /** 解析声明：要不要伪装、证书 DER 是什么。 */
    private fun buildDeclaration(
        requests: Boolean,
        metaData: Map<String, String>,
    ): SignatureDeclaration? {
        val hit = FAKE_SIGNATURE_KEYS.firstOrNull { metaData.containsKey(it) }
        val raw = hit?.let { metaData[it] }
        val der = raw?.let { decodeCertificate(it) }
        if (!requests && der == null) return null
        return SignatureDeclaration(
            requestsFakeSignature = requests,
            certificate = der,
            metaKey = hit,
        )
    }

    /**
     * 证书可以是 hex 或 base64（DER 的两种常见写法）。
     *
     * 判断依据：去掉空白后全是 hex 字符且长度为偶数 → hex，否则按 base64 试。
     */
    internal fun decodeCertificate(raw: String): ByteArray? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val compact = text.filter { !it.isWhitespace() }
        val isHex = compact.length % 2 == 0 && compact.all { it.isDigit() || it in "abcdefABCDEF" }
        if (isHex) {
            return runCatching {
                ByteArray(compact.length / 2) { i ->
                    ((Character.digit(compact[i * 2], 16) shl 4) or
                        Character.digit(compact[i * 2 + 1], 16)).toByte()
                }
            }.getOrNull()
        }
        return runCatching { android.util.Base64.decode(compact, android.util.Base64.DEFAULT) }
            .getOrNull()
    }

''' + anchor
assert anchor in s
s = s.replace(anchor, add, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('ManifestLauncher: 假签名声明解析已加入')
