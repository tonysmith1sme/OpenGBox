package com.tony.opengbox.core.engine.gms.proxy

import java.io.File

/**
 * 扫描一个已入库的 APK，判断它依赖哪些完整性校验。
 *
 * 关键字与 [IntegrityApi] 一一对应；命中数用于粗略衡量耦合深度。
 */
class IntegrityScanner {

    fun scan(packageName: String, apkPath: String): IntegrityReport {
        val start = System.currentTimeMillis()
        val apk = File(apkPath)
        val keywords = KEYWORDS.keys.toList()
        val hits = if (apk.isFile) DexStringScanner.scan(apk, keywords) else emptyMap()

        val findings = KEYWORDS.entries.mapNotNull { (kw, api) ->
            val count = hits[kw] ?: 0
            if (count <= 0) null else IntegrityFinding(api, count, listOf(kw))
        }.sortedByDescending { it.hits }

        return IntegrityReport(
            packageName = packageName,
            findings = findings,
            scannedDexCount = countDex(apk),
            elapsedMs = System.currentTimeMillis() - start,
        )
    }

    private fun countDex(apk: File): Int = runCatching {
        java.util.zip.ZipFile(apk).use { zip ->
            zip.entries().asSequence().count { it.name.matches(Regex("classes\\d*\\.dex")) }
        }
    }.getOrDefault(0)

    private companion object {
        /**
         * 关键字 → 校验类型。
         *
         * 说明：这些是**公开 SDK 的包名/类名特征**，命中即说明"引用了该 SDK"，
         * 不代表一定会校验失败——真正的判定要看服务端 verdict。
         */
        val KEYWORDS = linkedMapOf(
            "com.google.android.play.core.integrity" to IntegrityApi.PLAY_INTEGRITY,
            "com.google.android.play.core.expressintegrityservice" to IntegrityApi.PLAY_INTEGRITY_EXPRESS,
            "com.google.android.gms.safetynet" to IntegrityApi.SAFETYNET,
            "droidguard" to IntegrityApi.DROIDGUARD,
            "setAttestationChallenge" to IntegrityApi.KEY_ATTESTATION,
            "com.google.android.vending.licensing" to IntegrityApi.PLAY_LICENSING,
            "widevine" to IntegrityApi.DRM,
        )
    }
}
