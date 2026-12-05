package com.tony.opengbox.core.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.ByteArrayInputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * 判断"本机装的是 debug 版还是正式版"。
 *
 * 为什么需要：Release 里同时挂着 `-debug` 与 `-release` 两个包，两者**签名不同**。
 * 自动更新如果按名字随便挑一个，装错就会被系统拒绝
 * （`INSTALL_FAILED_UPDATE_INCOMPATIBLE`，界面显示"更新包与已安装应用的签名不一致"）。
 *
 * 判定方式：读自己这个包的签名证书，Subject 里含 `CN=Android Debug` 就是 debug 签名
 * （SDK 的默认 debug 证书 subject 固定，比 `BuildConfig.DEBUG` 更可靠 ——
 * Release 用 debug 密钥签名时 BuildConfig.DEBUG 仍是 false）。
 */
object BuildIdentity {

    /** true = 本机是 debug 签名安装的。读不出签名时退回 [fallback]。 */
    fun isDebugSigned(context: Context, fallback: Boolean = false): Boolean = runCatching {
        val pm = context.packageManager
        val pkg = context.packageName
        val signers = signersOf(pm, pkg) ?: return@runCatching fallback
        signers.any { subjectOf(it)?.contains("CN=Android Debug", ignoreCase = true) == true }
    }.getOrDefault(fallback)

    /** 已安装本应用的签名（DER）。 */
    fun installedSigners(context: Context): List<ByteArray> =
        runCatching { signersOf(context.packageManager, context.packageName) ?: emptyList() }
            .getOrDefault(emptyList())

    /** 某个 APK 文件的签名（DER）；低版本系统或解析失败时返回 null。 */
    fun archiveSigners(context: Context, apkPath: String): List<ByteArray>? = runCatching {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
            info?.signingInfo?.apkContentsSigners?.map { it.toByteArray() }
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
                ?.signatures?.map { it.toByteArray() }
        }
    }.getOrNull()

    private fun signersOf(pm: PackageManager, pkg: String): List<ByteArray>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners?.map { it.toByteArray() }
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
                .signatures?.map { it.toByteArray() }
        }

    private fun subjectOf(der: ByteArray): String? = runCatching {
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        cert.subjectX500Principal.name
    }.getOrNull()
}
