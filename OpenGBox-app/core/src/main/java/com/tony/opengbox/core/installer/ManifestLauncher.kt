package com.tony.opengbox.core.installer

import java.io.File

/**
 * 从 APK 内的二进制 `AndroidManifest.xml` 解析真正的 MAIN/LAUNCHER 组件。
 *
 * 为什么必须自己解析：`PackageManager.getPackageArchiveInfo()` 返回的
 * [android.content.pm.ActivityInfo] **不携带 intent-filter**，之前的启发式
 * （"名字含 MainActivity" → "第一个 exported" → "第一个 activity"）在
 * microG Services 上选中了 `PlacePickerActivity`（`exported` 顺序靠前），
 * 而真正的入口是：
 *
 * ```xml
 * <activity-alias android:name="org.microg.gms.ui.SettingsActivity"
 *                 android:targetActivity="org.microg.gms.ui.MainSettingsActivity">
 *     <intent-filter>
 *         <action android:name="android.intent.action.MAIN"/>
 *         <category android:name="android.intent.category.LAUNCHER"/>
 *     </intent-filter>
 * </activity-alias>
 * ```
 *
 * `activity-alias` 不是真实类，`getPackageArchiveInfo` 里它表现为
 * `<pkg>.SettingsActivity` 而 `targetActivity` 才是要实例化的类名。
 *
 * 解析的是 AXML（`resources.arsc` 之外的二进制 XML）：
 * 只处理字符串池与 START/END element，足够拿到组件名与 intent-filter。
 */
object ManifestLauncher {

    data class Result(
        /** 可直接启动的组件（`包名/类名`）；alias 已换成 targetActivity。 */
        val component: String?,
        /** alias 原始声明的 targetActivity（没有 alias 时为 null）。 */
        val targetActivity: String?,
        val note: String,
        /** manifest 里的签名伪装声明（没有声明时为 null）。 */
        val declaration: SignatureDeclaration? = null,
        val packageName: String? = null,
        val versionCode: Long? = null,
        val splitName: String? = null,
        val usesSplitName: String? = null,
        val configForSplit: String? = null,
        val isFeatureSplit: Boolean = false,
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
    }

    /** 应用用它声明「我想伪装签名」（与 microG / GBox 用的是同一个权限名）。 */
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
        // java.util.Base64 在 API 26+ 可用，且 JVM 单测里也能跑（android.util.Base64 是桩）
        return runCatching { java.util.Base64.getDecoder().decode(compact) }.getOrNull()
    }

    fun resolve(apk: File): Result = runCatching { parse(apk) }
        .getOrElse { Result(null, null, "解析失败：${it.javaClass.simpleName}: ${it.message}") }

    private fun parse(apk: File): Result {
        var pkgName: String? = null
        var manifestVersion: Long? = null
        var manifestSplit: String? = null
        var usesSplit: String? = null
        var configSplit: String? = null
        var featureSplit = false
        var requestsFakeSignature = false
        val metaData = LinkedHashMap<String, String>()

        // 当前正在解析的 activity / activity-alias
        var elemKind: String? = null
        var elemName: String? = null
        var elemTarget: String? = null
        var elemLaunched = false
        var inFilter = false
        var filterMain = false
        var filterLauncher = false

        var aliasComponent: String? = null
        var aliasTarget: String? = null
        var plainComponent: String? = null

        BinaryManifestXml.visit(apk) { start, _, tag, attrs ->
            if (start) {
                when (tag) {
                    "manifest" -> {
                        pkgName = attrs.plain("package")
                        manifestSplit = attrs.plain("split")
                        configSplit = attrs.plain("configForSplit")
                        featureSplit = attrs["isFeatureSplit"] == "true" || attrs["isFeatureSplit"] == "-1"
                        val low = attrs["versionCode"]?.toLongOrNull() ?: 0L
                        val high = attrs["versionCodeMajor"]?.toLongOrNull() ?: 0L
                        manifestVersion = (high shl 32) or (low and 0xffffffffL)
                    }

                    "uses-split" -> usesSplit = attrs["name"]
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
                    }
                    "activity", "activity-alias" -> {
                        elemKind = tag
                        elemName = attrs["name"]
                        elemTarget = attrs["targetActivity"]
                        elemLaunched = false
                    }
                    "intent-filter" -> {
                        inFilter = true
                        filterMain = false
                        filterLauncher = false
                    }
                    "action" -> if (inFilter && attrs["name"] == "android.intent.action.MAIN") {
                        filterMain = true
                    }
                    "category" -> if (inFilter &&
                        attrs["name"] == "android.intent.category.LAUNCHER"
                    ) {
                        filterLauncher = true
                    }
                }
            } else {
                when (tag) {
                    "intent-filter" -> {
                        if (filterMain && filterLauncher) elemLaunched = true
                        inFilter = false
                        filterMain = false
                        filterLauncher = false
                    }
                    "activity", "activity-alias" -> {
                        if (elemLaunched) {
                            val cls = elemName
                            if (!cls.isNullOrBlank()) {
                                if (elemKind == "activity-alias") {
                                    if (aliasComponent == null) {
                                        aliasComponent = cls
                                        aliasTarget = elemTarget
                                    }
                                } else if (plainComponent == null) {
                                    plainComponent = cls
                                }
                            }
                        }
                        elemKind = null
                        elemName = null
                        elemTarget = null
                        elemLaunched = false
                    }
                }
            }
        }

        val pkg = pkgName
        fun flatten(cls: String?): String? {
            if (cls.isNullOrBlank()) return null
            val full = when {
                cls.startsWith(".") -> (pkg ?: "") + cls
                !cls.contains('.') -> (pkg ?: "") + "." + cls
                else -> cls
            }
            return if (pkg.isNullOrBlank()) full else "$pkg/$full"
        }

        // alias 优先：manifest 语义里 alias 就是对外暴露的入口，
        // 但它不是真实类，实例化必须落到 targetActivity。
        val target = if (aliasComponent != null) aliasTarget else null
        val component = flatten(target) ?: flatten(aliasComponent) ?: flatten(plainComponent)
        val note = when {
            aliasComponent != null -> "activity-alias $aliasComponent → ${aliasTarget ?: "(未声明 target)"}"
            plainComponent != null -> "activity $plainComponent"
            else -> "manifest 里没有 MAIN+LAUNCHER 组件"
        }
        return Result(
            component = component,
            targetActivity = aliasTarget,
            note = note,
            declaration = buildDeclaration(requestsFakeSignature, metaData),
            packageName = pkgName,
            versionCode = manifestVersion,
            splitName = manifestSplit,
            usesSplitName = usesSplit,
            configForSplit = configSplit,
            isFeatureSplit = featureSplit,
        )
    }
}
