import io

# ---------- 1) SpoofSignatures：静态白名单 + 动态注册 ----------
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\spoof\SpoofSignatures.kt'
s = io.open(P, encoding='utf-8').read()

old = '''    private val TABLE: Map<String, ByteArray> = mapOf('''
new = '''    private val STATIC_TABLE: Map<String, ByteArray> = mapOf('''
assert old in s
s = s.replace(old, new, 1)

# 加动态表与注册接口
anchor = '''    /** 返回该包应当伪装的证书 DER；不需要伪装时为 null。 */
    fun certFor(packageName: String?): ByteArray? {
        if (packageName.isNullOrEmpty()) return null
        return TABLE[packageName]
    }'''
new2 = '''    /**
     * 运行时注册的证书（来自 guest APK 自己的 manifest 声明）。
     *
     * 优先级高于静态白名单：应用自己声明了要伪装成哪张证书，就以它为准——
     * 这正是 GBox 的通用协议，不必把包名写死。
     */
    private val dynamicTable = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    /** 注册一个「APK 自带证书」。@return true 表示登记成功（DER 非空） */
    fun register(packageName: String?, der: ByteArray?): Boolean {
        if (packageName.isNullOrEmpty() || der == null || der.isEmpty()) return false
        dynamicTable[packageName] = der
        return true
    }

    fun unregister(packageName: String?) {
        if (!packageName.isNullOrEmpty()) dynamicTable.remove(packageName)
    }

    /** 清空动态条目（切换实例/卸载时用），静态白名单不受影响。 */
    fun clearDynamic() = dynamicTable.clear()

    fun dynamicPackages(): List<String> = dynamicTable.keys.sorted()

    /** 返回该包应当伪装的证书 DER；不需要伪装时为 null。 */
    fun certFor(packageName: String?): ByteArray? {
        if (packageName.isNullOrEmpty()) return null
        // 动态优先：APK 自带的声明比内置白名单更具体
        return dynamicTable[packageName] ?: STATIC_TABLE[packageName]
    }'''
assert anchor in s
s = s.replace(anchor, new2, 1)

# spoofedPackages 合并两者
s = s.replace('''    /** 便于自检/日志：当前伪装表里有哪些包。 */
    fun spoofedPackages(): List<String> = TABLE.keys.toList()''',
              '''    /** 便于自检/日志：当前伪装表里有哪些包（含动态注册的）。 */
    fun spoofedPackages(): List<String> =
        (STATIC_TABLE.keys + dynamicTable.keys).distinct().sorted()''')

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('SpoofSignatures: 动态注册已加入')

# ---------- 2) GuestAppInstance：解析 APK 声明并注册 ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\client\GuestAppInstance.kt'
s2 = io.open(P2, encoding='utf-8').read()

old2 = '''        val packageManager = GuestPackageManager(host.packageManager, engine.gmsPackageState(), fakeUid)'''
new2 = '''        // 通用签名伪装协议：APK 若声明了 FAKE_PACKAGE_SIGNATURE 并在 meta-data 里带了
        // 证书，就把它登记为这个包的对外签名（优先于内置白名单）。
        runCatching {
            val declaration = com.tony.opengbox.core.installer.ManifestLauncher
                .resolve(apk).declaration
            val certificate = declaration?.certificate
            if (certificate != null) {
                com.tony.opengbox.core.engine.gms.spoof.SpoofSignatures
                    .register(app.packageName, certificate)
                log(
                    "签名伪装：APK 自带证书 ${certificate.size} 字节" +
                        "（meta-data=${declaration.metaKey}）",
                )
            } else if (declaration?.requestsFakeSignature == true) {
                log("签名伪装：APK 声明了 FAKE_PACKAGE_SIGNATURE，但 meta-data 里没有可用证书")
            }
        }.onFailure { log("签名伪装：解析 APK 声明失败（${it.javaClass.simpleName}）") }

        val packageManager = GuestPackageManager(host.packageManager, engine.gmsPackageState(), fakeUid)'''
assert old2 in s2
s2 = s2.replace(old2, new2, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('GuestAppInstance: 声明注册已接入')
