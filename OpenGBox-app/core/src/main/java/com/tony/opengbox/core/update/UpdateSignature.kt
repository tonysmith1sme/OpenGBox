package com.tony.opengbox.core.update

import android.content.Context

/**
 * 下载完、交给系统安装器**之前**的自检：更新包的签名必须与已安装版本一致。
 *
 * 不加这一层的话，签名不一致只会在系统安装器里炸出一句"更新包与已安装应用的签名不一致"，
 * 用户不知道是哪个包、也不知道该怎么办（这次 0.1.0 的自动更新就下错了 debug 包）。
 */
object UpdateSignature {

    sealed interface Verdict {
        /** 一致（或本机系统版本读不出签名，只能放行）。 */
        data class Match(val note: String) : Verdict

        /** 明确不一致：不要交给安装器。 */
        data class Mismatch(val installed: String, val incoming: String) : Verdict

        /** 读不出来（APK 损坏/低版本系统）：放行但标注。 */
        data class Unknown(val reason: String) : Verdict
    }

    fun check(context: Context, apkPath: String): Verdict {
        val installed = BuildIdentity.installedSigners(context)
        if (installed.isEmpty()) {
            return Verdict.Unknown("读不到已安装版本的签名")
        }
        val incoming = BuildIdentity.archiveSigners(context, apkPath)
            ?: return Verdict.Unknown("读不到更新包的签名（系统版本过低或文件损坏）")

        val installedDigests = installed.map { fingerprint(it) }.toSet()
        val incomingDigests = incoming.map { fingerprint(it) }.toSet()
        return if (installedDigests == incomingDigests) {
            Verdict.Match("签名一致（${incomingDigests.first().take(16)}…）")
        } else {
            Verdict.Mismatch(
                installed = installedDigests.firstOrNull()?.take(16) ?: "?",
                incoming = incomingDigests.firstOrNull()?.take(16) ?: "?",
            )
        }
    }

    /** 签名证书的 SHA-256（十六进制小写，便于日志比对）。 */
    fun fingerprint(der: ByteArray): String = runCatching {
        java.security.MessageDigest.getInstance("SHA-256").digest(der)
            .joinToString("") { "%02x".format(it) }
    }.getOrDefault("?")
}
