package com.tony.opengbox.core.engine.gms.spoof

import android.content.pm.Signature
import android.os.Build
import java.lang.reflect.Constructor

/**
 * 构造一个「看起来是正版签名」的 [android.content.pm.SigningInfo]。
 *
 * `PackageInfo.signatures`（`GET_SIGNATURES`）在 API 28 起已被废弃，
 * 新代码普遍改用 `PackageInfo.signingInfo`（`GET_SIGNING_CERTIFICATES`）。
 * 只改前者的话，同一个应用换一种查询方式就能看出签名是假的，所以两者必须一起伪装。
 *
 * 麻烦在于 `SigningInfo` 与它内部持有的 `SigningDetails` 都是 @hide，
 * 构造器签名还跨版本变动：
 *
 * - API 28：`SigningDetails(Signature[], int, Signature[])`
 * - API 30+：另有 `SigningDetails(Signature[], int)`
 * - 所有版本：`SigningInfo(SigningDetails)`
 *
 * 所以这里按"参数从少到多"逐个尝试，全部失败再退到 `Unsafe.allocateInstance`
 * 直接分配、回填 `mSigningDetails` 字段。
 */
object SigningInfoSpoof {

    /** AOSP `SigningDetails.SIGNING_BLOCK_V3`。 */
    private const val SIGNING_BLOCK_V3 = 3

    /** 上一次构造失败的说明，便于诊断（不参与逻辑）。 */
    var lastNote: String = ""
        private set

    /** 当前设备/版本上能否伪造（构造一次空签名试探，结果缓存）。 */
    private val usableProbe: Boolean by lazy {
        Build.VERSION.SDK_INT >= 28 &&
            runCatching {
                Class.forName("android.content.pm.SigningInfo")
                Class.forName("android.content.pm.SigningDetails")
            }.isSuccess
    }

    fun isUsable(): Boolean = usableProbe

    /**
     * @return 伪装的 `SigningInfo`；API < 28 或构造失败时返回 null
     *         （调用方应保留原值，宁可少伪装也不要写出半个对象）。
     */
    fun create(certs: Array<Signature>): Any? {
        if (Build.VERSION.SDK_INT < 28 || certs.isEmpty()) return null
        lastNote = ""

        val notes = ArrayList<String>(3)
        // API 34+ 的新构造（实测 Android 15）：
        //   SigningInfo(int schemeVersion, Collection<Signature>, Collection<PublicKey>, Collection<Signature>)
        constructModern(certs)?.let {
            lastNote = "modern"
            return it
        }
        notes += "modern: $lastNote"

        constructByReflection(certs)?.let {
            lastNote = "reflection"
            return it
        }
        notes += "reflection: $lastNote"
        constructByUnsafe(certs)?.let {
            lastNote = "unsafe"
            return it
        }
        notes += "unsafe: $lastNote"
        lastNote = notes.joinToString("；") + "｜" + describe()
        return null
    }

    /**
     * 打印平台类的真实结构（字段名 / 构造器签名）。
     *
     * 这两个类是 @hide，字段名跨版本可能变；构造失败时把它写进日志，
     * 免得每次都靠猜。
     */
    fun describe(): String = runCatching {
        buildString {
            append("SigningDetails{")
            runCatching {
                val c = Class.forName("android.content.pm.SigningDetails")
                c.declaredConstructors.forEach { ctor ->
                    append(ctor.toGenericString().substringAfterLast('(').let { "(" + it })
                    append(' ')
                }
                append("fields=")
                append(c.declaredFields.joinToString(",") { it.name })
            }.onFailure { append("ERR ").append(it.javaClass.simpleName) }
            append("} SigningInfo{")
            runCatching {
                val c = Class.forName("android.content.pm.SigningInfo")
                c.declaredConstructors.forEach { ctor ->
                    append(ctor.toGenericString().substringAfterLast('(').let { "(" + it })
                    append(' ')
                }
                append("fields=")
                append(c.declaredFields.joinToString(",") { it.name })
            }.onFailure { append("ERR ").append(it.javaClass.simpleName) }
            append('}')
        }
    }.getOrElse { "describe-failed" }

    /**
     * Android 14/15 的新路径。
     *
     * 这些版本里 `SigningInfo` 多了一个包级构造：
     * `SigningInfo(int signatureSchemeVersion, Collection<Signature> signatures,
     *  Collection<PublicKey> publicKeys, Collection<Signature> pastSigningCertificates)`，
     * 而 `SigningDetails` 已经拿不到字段和构造（实测 `declaredFields` 为空），
     * 老路径在这些版本上必然失败。
     */
    private fun constructModern(certs: Array<Signature>): Any? {
        val infoClass = runCatching { Class.forName("android.content.pm.SigningInfo") }
            .getOrNull() ?: return null
        val ctor = infoClass.declaredConstructors.firstOrNull { c ->
            c.parameterCount == 4 &&
                c.parameterTypes[0] == java.lang.Integer.TYPE &&
                c.parameterTypes.drop(1).all { it == java.util.Collection::class.java }
        } ?: run {
            lastNote = "没有 4 参数 Collection 构造"
            return null
        }

        val publicKeys = certs.mapNotNull { publicKeyOf(it) }
        if (publicKeys.isEmpty()) {
            lastNote = "证书里解析不出公钥"
            return null
        }
        return runCatching {
            ctor.isAccessible = true
            // 参数顺序：schemeVersion, signatures, publicKeys, pastSigningCertificates
            ctor.newInstance(SIGNING_BLOCK_V3, certs.toList(), publicKeys, emptyList<Signature>())
        }.onFailure {
            lastNote = "modern 构造抛 ${it.javaClass.simpleName}: ${it.message}"
        }.getOrNull()
    }

    private fun publicKeyOf(signature: Signature): java.security.PublicKey? = runCatching {
        val factory = java.security.cert.CertificateFactory.getInstance("X.509")
        val cert = factory.generateCertificate(
            java.io.ByteArrayInputStream(signature.toByteArray()),
        ) as java.security.cert.X509Certificate
        cert.publicKey
    }.getOrNull()

    // ---------------------------------------------------------------- 反射

    private fun constructByReflection(certs: Array<Signature>): Any? {
        val detailsClass = runCatching { Class.forName("android.content.pm.SigningDetails") }
            .getOrNull() ?: run {
            lastNote = "找不到 SigningDetails"
            return null
        }

        val details = buildDetails(detailsClass, certs) ?: return null

        val infoClass = runCatching { Class.forName("android.content.pm.SigningInfo") }
            .getOrNull() ?: run {
            lastNote = "找不到 SigningInfo"
            return null
        }
        val ctor = infoClass.declaredConstructors.firstOrNull {
            it.parameterCount == 1 && it.parameterTypes[0] == detailsClass
        } ?: run {
            lastNote = "SigningInfo(SigningDetails) 构造缺失"
            return null
        }
        return runCatching {
            ctor.isAccessible = true
            ctor.newInstance(details)
        }.onFailure { lastNote = "SigningInfo 构造抛 ${it.javaClass.simpleName}" }.getOrNull()
    }

    private fun buildDetails(detailsClass: Class<*>, certs: Array<Signature>): Any? {
        val signatureArrayClass = java.lang.reflect.Array.newInstance(Signature::class.java, 0).javaClass
        val candidates: List<Constructor<*>> = detailsClass.declaredConstructors
            .filter { it.parameterTypes.isNotEmpty() && it.parameterTypes[0] == signatureArrayClass }
            .sortedBy { it.parameterCount }

        for (ctor in candidates) {
            val built = runCatching {
                ctor.isAccessible = true
                when (ctor.parameterCount) {
                    // (Signature[], int)
                    2 -> ctor.newInstance(certs, SIGNING_BLOCK_V3)
                    // (Signature[], int, Signature[])：pastSigningCertificates 传 null
                    3 -> ctor.newInstance(certs, SIGNING_BLOCK_V3, null)
                    // (Signature[], int, Signature[], boolean) 之类的变体：多出来的参数补零值
                    else -> ctor.newInstance(
                        *Array(ctor.parameterCount) { index ->
                            when (index) {
                                0 -> certs
                                1 -> SIGNING_BLOCK_V3
                                else -> defaultValueFor(ctor.parameterTypes[index])
                            }
                        },
                    )
                }
            }.getOrNull()
            if (built != null) return built
        }
        lastNote = "SigningDetails 构造不可用（候选 ${candidates.size} 个全部失败）"
        return null
    }

    private fun defaultValueFor(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        else -> null
    }

    // ---------------------------------------------------------------- 兜底

    /**
     * 反射全部失败时：直接分配实例再回填字段。
     *
     * `SigningInfo` 与 `SigningDetails` 都是 final class，无法代理；但它们的字段
     * 结构简单（一个 `mSigningDetails`，内部一个 `mSignatures` + 版本号），
     * 用 Unsafe 分配后按字段名填即可。
     */
    private fun constructByUnsafe(certs: Array<Signature>): Any? {
        val unsafe = UnsafeAccess.unsafe ?: run {
            if (lastNote.isEmpty()) lastNote = "Unsafe 不可用"
            return null
        }
        return runCatching {
            val detailsClass = Class.forName("android.content.pm.SigningDetails")
            val details = unsafe.allocateInstance(detailsClass)
            var detailErr = ""
            runCatching { setField(unsafe, detailsClass, details, "mSignatures", certs) }
                .onFailure { detailErr = "mSignatures?${it.javaClass.simpleName} " }
            runCatching {
                setField(unsafe, detailsClass, details, "mSignatureSchemeVersion", SIGNING_BLOCK_V3)
            }.onFailure { detailErr += "mSignatureSchemeVersion?${it.javaClass.simpleName} " }
            runCatching { setField(unsafe, detailsClass, details, "mPastSigningCertificates", null) }
            if (detailErr.isNotEmpty()) lastNote = detailErr.trim()

            val infoClass = Class.forName("android.content.pm.SigningInfo")
            val info = unsafe.allocateInstance(infoClass)
            setField(unsafe, infoClass, info, "mSigningDetails", details)
            info as Any
        }.onFailure { lastNote = "Unsafe 回填失败：${it.javaClass.simpleName}" }.getOrNull()
    }

    private fun setField(unsafe: sun.misc.Unsafe, owner: Class<*>, target: Any, name: String, value: Any?) {
        val field = owner.getDeclaredField(name)
        val offset = unsafe.objectFieldOffset(field)
        when (field.type) {
            java.lang.Integer.TYPE -> unsafe.putInt(target, offset, value as Int)
            java.lang.Long.TYPE -> unsafe.putLong(target, offset, value as Long)
            java.lang.Boolean.TYPE -> unsafe.putBoolean(target, offset, value as Boolean)
            else -> unsafe.putObject(target, offset, value)
        }
    }

    /** 拿 `sun.misc.Unsafe`（隐藏 API，走反射拿 `theUnsafe` 字段）。 */
    private object UnsafeAccess {
        val unsafe: sun.misc.Unsafe? by lazy {
            runCatching {
                val clazz = Class.forName("sun.misc.Unsafe")
                val field = clazz.getDeclaredField("theUnsafe")
                field.isAccessible = true
                field.get(null) as sun.misc.Unsafe
            }.getOrNull()
        }
    }
}
