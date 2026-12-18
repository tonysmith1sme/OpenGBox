package com.tony.opengbox.core.installer

import android.os.Build
import com.android.apksig.ApkVerifier
import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File

/** Inspect the actual staged bytes before replacing even one installed file.
 * Trust neither session filenames nor a guest-supplied package manager result. */
object ApkSetVerifier {
    class Rejected(val status: Int, message: String) : IllegalArgumentException(message)

    private fun signers(file: File): List<String> {
        val result = try {
            ApkVerifier.Builder(file)
                .setMinCheckedPlatformVersion(Build.VERSION.SDK_INT)
                .setMaxCheckedPlatformVersion(Build.VERSION.SDK_INT)
                .build().verify()
        } catch (failure: Exception) {
            throw Rejected(-103, "无法验证安装包签名（${failure.javaClass.simpleName}）")
        }
        if (!result.isVerified || result.signerCertificates.isEmpty()) throw Rejected(-103, "安装包签名无效")
        return result.signerCertificates.map { ApkInspector.sha256(it.encoded) }.distinct().sorted()
    }

    /** Read-only check of an installed set, without creating an install session. */
    fun verifyInstalled(app: InstalledApp) {
        verify(app, app, com.tony.opengbox.core.engine.client.GuestApkFiles.requireComplete(app))
    }

    internal fun verify(desired: InstalledApp, existing: InstalledApp?, staged: List<File>): List<String> {
        val pkg = desired.packageName
        val version = desired.versionCode
        ApkSetIdentity.validateBase(pkg, version, ManifestLauncher.resolve(staged.first()))?.let {
            throw Rejected(-2, it)
        }
        val splits = staged.drop(1)
        val manifests = splits.map(ManifestLauncher::resolve)
        ApkSetIdentity.validate(pkg, version, manifests)?.let { throw Rejected(-2, it) }
        if (desired.splitNames.isNotEmpty() && manifests.map { it.splitName } != desired.splitNames) {
            throw Rejected(-2, "安装期间分包发生变化")
        }
        val signer = signers(staged.first())
        if (existing != null) {
            val previous = existing.signatures.ifEmpty { signers(File(existing.apkPath)) }
            if (previous.toSet() != signer.toSet()) throw Rejected(-7, "应用签名与已安装版本不一致")
        }
        for (file in splits) {
            if (signers(file) != signer) throw Rejected(-104, "分包签名与基础包不一致")
        }
        return signer
    }
}
