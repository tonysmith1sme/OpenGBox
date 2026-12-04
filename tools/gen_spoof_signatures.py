import io, os

google = io.open(r'E:\OpenGBox\.verify\certs\google-cert.hex', encoding='ascii').read().strip()
microg = io.open(r'E:\OpenGBox\.verify\certs\microg.hex', encoding='ascii').read().strip() \
    if os.path.exists(r'E:\OpenGBox\.verify\certs\microg.hex') else None

assert len(google) == 2190, 'google cert hex 长度异常: %d' % len(google)
assert microg and len(microg) == 1316, 'microg cert hex 异常: %s' % (len(microg) if microg else None)


def wrap(hex_str, indent='            ', width=96):
    parts = [hex_str[i:i + width] for i in range(0, len(hex_str), width)]
    lines = []
    for i, part in enumerate(parts):
        suffix = ' +' if i < len(parts) - 1 else ''
        lines.append(indent + '"%s"%s' % (part, suffix))
    return '\n'.join(lines)


kt = '''package com.tony.opengbox.core.engine.gms.spoof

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
%s
    )

    /** microG 自编译签名（`CN=mg`），用于需要「容器内 microG 与自身一致」的场景。 */
    private val MICROG_CERT: ByteArray = hexToBytes(
%s
    )

    /**
     * 包名 → 应当对外呈现的证书。
     *
     * 只列「官方签名是确定公开信息」的包；不在表里的包一律返回 null，
     * 交给真实签名（容器里就是它们自己的签名）。
     */
    private val TABLE: Map<String, ByteArray> = mapOf(
        // GMS 三件套：应用校验「有没有装官方 Google 服务」时看的就是它们
        "com.google.android.gms" to GOOGLE_ANDROID_CERT,
        "com.android.vending" to GOOGLE_ANDROID_CERT,
        "com.google.android.gsf" to GOOGLE_ANDROID_CERT,
        // Google 自带应用里最常被单独校验签名的一个
        "com.android.chrome" to GOOGLE_ANDROID_CERT,
    )

    /** 返回该包应当伪装的证书 DER；不需要伪装时为 null。 */
    fun certFor(packageName: String?): ByteArray? {
        if (packageName.isNullOrEmpty()) return null
        return TABLE[packageName]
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

    /** 便于自检/日志：当前伪装表里有哪些包。 */
    fun spoofedPackages(): List<String> = TABLE.keys.toList()

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.filter { !it.isWhitespace() }
        require(clean.length %% 2 == 0) { "hex 长度必须是偶数" }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = ((Character.digit(clean[i * 2], 16) shl 4) or
                Character.digit(clean[i * 2 + 1], 16)).toByte()
        }
        return out
    }
}
''' % (wrap(google), wrap(microg))

out_path = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\gms\spoof\SpoofSignatures.kt'
os.makedirs(os.path.dirname(out_path), exist_ok=True)
io.open(out_path, 'w', encoding='utf-8', newline='\n').write(kt)
print('written', out_path, len(kt), 'chars')
