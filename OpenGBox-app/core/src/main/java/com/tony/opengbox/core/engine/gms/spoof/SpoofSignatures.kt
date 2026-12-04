package com.tony.opengbox.core.engine.gms.spoof

import android.content.pm.Signature

/**
 * 容器内的签名伪装：把「guest 声明的包」的签名换成正版证书。
 *
 * 为什么要这么做：microG 是第三方重编译，签名不是 Google 的。很多应用（含 microG
 * 自己的自检）会拿 `PackageManager` 读到的证书摘要与官方 SHA-1 常量比对，不一致就
 * 拒绝工作。而签名校验本质上**只比对证书字节**，不验证「这个 APK 是否真被该证书签过」 ——
 * 所以只要有官方证书的 DER（公钥部分，公开信息），不需要私钥、不需要 root、
 * 也不需要 ROM 的 signature spoofing 补丁。
 *
 * 证书来源：从 GBox 内置的 `gpstore400013.apk`（Google 官方 Play Store）中提取，
 * `subject = CN=Android, OU=Android, O=Google Inc., L=Mountain View, ST=California, C=US`，
 * SHA-1 = `38918a453d07199354f8b19af05ec6562ced5788`，DER 1095 字节。
 * 这串与 GBox 在 `pm/k.java` 里硬编码给 `com.android.chrome` 的证书完全一致。
 */
object SpoofSignatures {

    /** Google 的 Android 签名证书（Play Store / GMS / Chrome 共用）。 */
    private val GOOGLE_ANDROID_CERT: ByteArray = hexToBytes(
            "308204433082032ba003020102020900c2e08746644a308d300d06092a864886f70d01010405003074310b3009060355" +
            "040613025553311330110603550408130a43616c69666f726e6961311630140603550407130d4d6f756e7461696e2056" +
            "69657731143012060355040a130b476f6f676c6520496e632e3110300e060355040b1307416e64726f69643110300e06" +
            "035504031307416e64726f6964301e170d3038303832313233313333345a170d3336303130373233313333345a307431" +
            "0b3009060355040613025553311330110603550408130a43616c69666f726e6961311630140603550407130d4d6f756e" +
            "7461696e205669657731143012060355040a130b476f6f676c6520496e632e3110300e060355040b1307416e64726f69" +
            "643110300e06035504031307416e64726f696430820120300d06092a864886f70d01010105000382010d003082010802" +
            "82010100ab562e00d83ba208ae0a966f124e29da11f2ab56d08f58e2cca91303e9b754d372f640a71b1dcb130967624e" +
            "4656a7776a92193db2e5bfb724a91e77188b0e6a47a43b33d9609b77183145ccdf7b2e586674c9e1565b1f4c6a5955bf" +
            "f251a63dabf9c55c27222252e875e4f8154a645f897168c0b1bfc612eabf785769bb34aa7984dc7e2ea2764cae8307d8" +
            "c17154d7ee5f64a51a44a602c249054157dc02cd5f5c0e55fbef8519fbe327f0b1511692c5a06f19d18385f5c4dbc2d6" +
            "b93f68cc2979c70e18ab93866b3bd5db8999552a0e3b4c99df58fb918bedc182ba35e003c1b4b10dd244a8ee24fffd33" +
            "3872ab5221985edab0fc0d0b145b6aa192858e79020103a381d93081d6301d0603551d0e04160414c77d8cc221175625" +
            "9a7fd382df6be398e4d786a53081a60603551d2304819e30819b8014c77d8cc2211756259a7fd382df6be398e4d786a5" +
            "a178a4763074310b3009060355040613025553311330110603550408130a43616c69666f726e69613116301406035504" +
            "07130d4d6f756e7461696e205669657731143012060355040a130b476f6f676c6520496e632e3110300e060355040b13" +
            "07416e64726f69643110300e06035504031307416e64726f6964820900c2e08746644a308d300c0603551d1304053003" +
            "0101ff300d06092a864886f70d010104050003820101006dd252ceef85302c360aaace939bcff2cca904bb5d7a1661f8" +
            "ae46b2994204d0ff4a68c7ed1a531ec4595a623ce60763b167297a7ae35712c407f208f0cb109429124d7b106219c084" +
            "ca3eb3f9ad5fb871ef92269a8be28bf16d44c8d9a08e6cb2f005bb3fe2cb96447e868e731076ad45b33f6009ea19c161" +
            "e62641aa99271dfd5228c5c587875ddb7f452758d661f6cc0cccb7352e424cc4365c523532f7325137593c4ae341f4db" +
            "41edda0d0b1071a7c440f0fe9ea01cb627ca674369d084bd2fd911ff06cdbf2cfa10dc0f893ae35762919048c7efc64c" +
            "7144178342f70581c9de573af55b390dd7fdb9418631895d5f759f30112687ff621410c069308a"
    )

    /** microG 自编译签名（`CN=mg`），用于需要「容器内 microG 与自身一致」的场景。 */
    private val MICROG_CERT: ByteArray = hexToBytes(
            "3082028e30820176020101300d06092a864886f70d01010b0500300d310b300906035504030c026d67301e170d323330" +
            "3532393037303335355a170d3438303532323037303335355a300d310b300906035504030c026d6730820122300d0609" +
            "2a864886f70d01010105000382010f003082010a0282010100a3d012ac0d8849a0699ee1c379c7632bb29fbcd4f3e4e7" +
            "0eb94eb6cc99aabbf82ae137b7013a15b718624384b1f93eb7518ede40af87da3f00eed1d910da6429399373ac3f5223" +
            "a326fbe4dc99b3ab66541db85cd9c52b5cd8b42ed8155dd199252e3ec4b5ad9f1b581c2576fc67155989078b72b34991" +
            "48a8011d64d3fcdb3abcfcee68c9c854e0c8c9e81dcdfb4fcc738ef2018ade3530c576b11eb167ceea10c604c3062276" +
            "bdefdd27912c5fe1c5915cbbcfd4b4b87e565eb9f34d5dd4b7030ec82c3f249e3794e6805531faee6eea223335f5fa08" +
            "420f3dfb7933794796ff00c6a0007a8ba4cc04fc4f2a44589072fa1c79e3f068b5d728bae8245c55030203010001300d" +
            "06092a864886f70d01010b0500038201010022dd038135e66e660d2734d11d633af2dc5c0ec1707e0484ce2fcb3da09b" +
            "40f8bc708c360d3b6ac65c16c7c6b0c80818df58c8ec7e7e813707588df00883240d2080bc4381ce67dd5796fbc158b3" +
            "23e01feb6f1ed53dac4d52d78236aa69b6a9c886e7f79c39b90a6c1e9c052404c9cf2c1aaa6d46f1207d39d828ab3564" +
            "1265a721ee51b60accc9fcbe41218b222a7737ee1c52d1b3e66ff2aa09c8738e8a6b645df27b7940d980dcd905d8c55d" +
            "32ded4af22a9571df61bffe7899a7f8bb9aea2d4112e1ec753638fe559ad32f1e79a2d8a1b496dfb98d39995eb0ca2f9" +
            "dc34e2c67c49d54cbe46b5b6d360f8b632b6a87e9ffb1f67866e605da22d021ec770"
    )

    /**
     * 包名 → 应当对外呈现的证书。
     *
     * 只列「官方签名是确定公开信息」的包；不在表里的包一律返回 null，
     * 交给真实签名（容器里就是它们自己的签名）。
     */
    private val STATIC_TABLE: Map<String, ByteArray> = mapOf(
        // GMS 三件套：应用校验「有没有装官方 Google 服务」时看的就是它们
        "com.google.android.gms" to GOOGLE_ANDROID_CERT,
        "com.android.vending" to GOOGLE_ANDROID_CERT,
        "com.google.android.gsf" to GOOGLE_ANDROID_CERT,
        // Google 自带应用里最常被单独校验签名的一个
        "com.android.chrome" to GOOGLE_ANDROID_CERT,
    )

    /**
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
    }

    /** 返回该包应当伪装的 [Signature]；不需要伪装时为 null。 */
    fun signatureFor(packageName: String?): Signature? {
        val der = certFor(packageName) ?: return null
        return runCatching { Signature(der) }.getOrNull()
    }

    /** 该包是否在伪装表里。 */
    fun isSpoofed(packageName: String?): Boolean = certFor(packageName) != null

    /** 两个包是否应当被视为「同签名」（都伪装成同一张证书时成立）。 */
    fun sameIdentity(a: String?, b: String?): Boolean {
        val ca = certFor(a)
        val cb = certFor(b)
        return ca != null && cb != null && ca.contentEquals(cb)
    }

    /** 便于自检/日志：当前伪装表里有哪些包（含动态注册的）。 */
    fun spoofedPackages(): List<String> =
        (STATIC_TABLE.keys + dynamicTable.keys).distinct().sorted()

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.filter { !it.isWhitespace() }
        require(clean.length % 2 == 0) { "hex 长度必须是偶数" }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = ((Character.digit(clean[i * 2], 16) shl 4) or
                Character.digit(clean[i * 2 + 1], 16)).toByte()
        }
        return out
    }
}
