package com.tony.opengbox.core.installer

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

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

    private const val RES_STRING_POOL = 0x0001
    private const val RES_XML_START_ELEMENT = 0x0102
    private const val RES_XML_END_ELEMENT = 0x0103
    private const val TYPE_STRING = 0x03
    private const val UTF8_FLAG = 0x100

    fun resolve(apk: File): Result = runCatching {
        val bytes = ZipFile(apk).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml")
                ?: return Result(null, null, "APK 内没有 AndroidManifest.xml")
            zip.getInputStream(entry).use { it.readBytes() }
        }
        if (bytes.size < 16) return Result(null, null, "manifest 太短")
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.getShort(0).toInt() and 0xFFFF
        if (magic != 0x0003) {
            return Result(null, null, "不是二进制 XML（magic=0x%04x）".format(magic))
        }
        parse(buf, bytes)
    }.getOrElse { Result(null, null, "解析失败：${it.javaClass.simpleName}: ${it.message}") }

    private fun parse(buf: ByteBuffer, bytes: ByteArray): Result {
        var off = 8
        var strings = emptyArray<String>()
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
        var elemHasMain = false
        var elemHasLauncher = false
        var inFilter = false
        var filterMain = false
        var filterLauncher = false

        var aliasComponent: String? = null
        var aliasTarget: String? = null
        var plainComponent: String? = null

        while (off + 8 <= bytes.size) {
            val type = buf.getShort(off).toInt() and 0xFFFF
            val headerSize = buf.getShort(off + 2).toInt() and 0xFFFF
            val size = buf.getInt(off + 4)
            if (size <= 0 || off + size > bytes.size) break

            when (type) {
                RES_STRING_POOL -> strings = readStringPool(buf, off)
                RES_XML_START_ELEMENT -> {
                    val ext = off + headerSize
                    if (ext + 20 <= bytes.size) {
                        val tag = str(strings, buf.getInt(ext + 4))
                        val attrStart = buf.getShort(ext + 8).toInt() and 0xFFFF
                        val attrSize = buf.getShort(ext + 10).toInt() and 0xFFFF
                        val attrCount = buf.getShort(ext + 12).toInt() and 0xFFFF
                        val attrs = attrs(buf, strings, ext, attrStart, attrSize, attrCount)

                        when (tag) {
                            "manifest" -> {
                                pkgName = attrs["package"]
                                manifestSplit = attrs["split"]
                                configSplit = attrs["configForSplit"]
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
                                elemHasMain = false
                                elemHasLauncher = false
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
                    }
                }

                RES_XML_END_ELEMENT -> {
                    val ext = off + headerSize
                    val tag = if (ext + 8 <= bytes.size) str(strings, buf.getInt(ext + 4)) else null
                    when (tag) {
                        "action" -> if (filterMain) elemHasMain = true
                        "category" -> if (filterLauncher) elemHasLauncher = true
                        "intent-filter" -> {
                            inFilter = false
                            filterMain = false
                            filterLauncher = false
                        }
                        "activity", "activity-alias" -> {
                            val launched = elemHasMain && elemHasLauncher
                            if (launched) {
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
                            elemHasMain = false
                            elemHasLauncher = false
                        }
                    }
                }
            }
            off += size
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

    /** 读一个 START_ELEMENT 的全部属性：name → string 值。 */
    private fun attrs(
        buf: ByteBuffer,
        strings: Array<String>,
        ext: Int,
        attrStart: Int,
        attrSize: Int,
        attrCount: Int,
    ): Map<String, String> {
        if (attrSize <= 0) return emptyMap()
        val out = HashMap<String, String>(attrCount.coerceAtLeast(4))
        for (i in 0 until attrCount) {
            val p = ext + attrStart + i * attrSize
            if (p + 20 > buf.capacity()) break
            val nameIdx = buf.getInt(p + 4)
            val rawIdx = buf.getInt(p + 8)
            val dataType = buf.get(p + 15).toInt() and 0xFF
            val data = buf.getInt(p + 16)
            val key = str(strings, nameIdx) ?: continue
            val value = when {
                dataType == TYPE_STRING -> str(strings, data)
                dataType == 0x10 || dataType == 0x11 -> data.toString()
                dataType == 0x12 -> (data != 0).toString()
                rawIdx >= 0 -> str(strings, rawIdx)
                else -> null
            }
            if (value != null) out[key] = value
        }
        return out
    }

    private fun readStringPool(buf: ByteBuffer, chunkOff: Int): Array<String> {
        val headerSize = buf.getShort(chunkOff + 2).toInt() and 0xFFFF
        val count = buf.getInt(chunkOff + 8)
        val flags = buf.getInt(chunkOff + 16)
        val stringsStart = buf.getInt(chunkOff + 20)
        if (count <= 0) return emptyArray()
        val utf8 = (flags and UTF8_FLAG) != 0
        val base = chunkOff + stringsStart
        val out = arrayOfNulls<String>(count)
        for (i in 0 until count) {
            val offPos = chunkOff + headerSize + i * 4
            if (offPos + 4 > buf.capacity()) break
            val idx = base + buf.getInt(offPos)
            out[i] = if (utf8) readUtf8(buf, idx) else readUtf16(buf, idx)
        }
        @Suppress("UNCHECKED_CAST")
        return out as Array<String>
    }

    private fun readUtf8(buf: ByteBuffer, at: Int): String? {
        var p = at
        if (p >= buf.capacity()) return null
        // utf16 长度（1–2 字节）
        var v = buf.get(p).toInt() and 0xFF
        p += 1
        if ((v and 0x80) != 0) {
            v = ((v and 0x7F) shl 8) or (buf.get(p).toInt() and 0xFF)
            p += 1
        }
        // 字节长度（1–2 字节）
        var len = buf.get(p).toInt() and 0xFF
        p += 1
        if ((len and 0x80) != 0) {
            len = ((len and 0x7F) shl 8) or (buf.get(p).toInt() and 0xFF)
            p += 1
        }
        if (len <= 0 || p + len > buf.capacity()) return if (len == 0) "" else null
        val bytes = ByteArray(len)
        for (i in 0 until len) bytes[i] = buf.get(p + i)
        return String(bytes, Charsets.UTF_8)
    }

    private fun readUtf16(buf: ByteBuffer, at: Int): String? {
        var p = at
        if (p + 2 > buf.capacity()) return null
        var len = buf.getShort(p).toInt() and 0xFFFF
        p += 2
        if ((len and 0x8000) != 0) {
            len = ((len and 0x7FFF) shl 16) or (buf.getShort(p).toInt() and 0xFFFF)
            p += 2
        }
        if (len <= 0) return ""
        if (p + len * 2 > buf.capacity()) return null
        val chars = CharArray(len)
        for (i in 0 until len) chars[i] = buf.getChar(p + i * 2)
        return String(chars)
    }

    private fun str(strings: Array<String>, idx: Int): String? =
        if (idx in strings.indices) strings[idx] else null
}
