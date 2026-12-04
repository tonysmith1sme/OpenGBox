package com.tony.opengbox.core.installer

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/** APK 解析结果（安装前的“体检报告”）。 */
data class ApkInfo(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val abi: String,
    val launchComponent: String?,
    val signatures: List<String>,
    val sizeBytes: Long,
    val icon: Bitmap?,
)

sealed interface InspectResult {
    data class Ok(val info: ApkInfo) : InspectResult
    data class Error(val reason: String) : InspectResult
}

/**
 * 用系统 PackageManager 解析**未安装**的 APK（`getPackageArchiveInfo`），不需要安装进系统。
 * 这是"容器库"能独立于系统安装状态工作的基础。
 *
 * 也接受**APK 容器**（`.apks` / `.xapk` / `.apkm` / `.apkx`，或改名成 `.apk` 的 ZIP）：
 * 先交给 [BundleExtractor] 解出 base APK 再解析。这样任何调用点（安装、预览、校验）
 * 都不用各自处理"文件可能是压缩包"这件事。
 */
class ApkInspector(private val context: Context) {

    @Suppress("DEPRECATION")
    fun inspect(file: File): InspectResult {
        if (!file.isFile || file.length() <= 0L) return InspectResult.Error("安装包文件不存在或为空")

        // 容器 → 解出 base APK 再解析；普通 APK 这里拿到 null，直接往下走
        val workDir = File(context.cacheDir, "inspect-${System.currentTimeMillis()}")
        val bundle = BundleExtractor(context).extractIfContainer(file, workDir).getOrNull()
        if (bundle == null) {
            workDir.deleteRecursively()
            return inspectApk(file)
        }

        return try {
            when (val r = inspectApk(bundle.base)) {
                is InspectResult.Ok -> InspectResult.Ok(r.info)
                is InspectResult.Error -> InspectResult.Error("[${bundle.kind.label}] ${r.reason}")
            }
        } finally {
            bundle.cleanup()
        }
    }

    @Suppress("DEPRECATION")
    private fun inspectApk(apk: File): InspectResult {
        val pm = context.packageManager
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_SIGNATURES
        val pi = runCatching { pm.getPackageArchiveInfo(apk.absolutePath, flags) }
            .getOrNull() ?: return InspectResult.Error("无法解析 APK（可能不是合法安装包）")

        val ai = pi.applicationInfo ?: return InspectResult.Error("APK 缺少 applicationInfo")
        // 解析存档 APK 的资源/图标必须先补齐这两个路径
        ai.sourceDir = apk.absolutePath
        ai.publicSourceDir = apk.absolutePath

        val label = runCatching { pm.getApplicationLabel(ai).toString() }
            .getOrDefault(pi.packageName)

        val icon = runCatching { pm.getApplicationIcon(ai) }.getOrNull()?.toBitmap(96)

        val signatures = pi.signatures
            ?.map { sha256(it.toByteArray()) }
            ?.distinct()
            .orEmpty()

        return InspectResult.Ok(
            ApkInfo(
                packageName = pi.packageName,
                label = label,
                versionName = pi.versionName.orEmpty(),
                versionCode = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong(),
                minSdk = ai.minSdkVersion,
                targetSdk = ai.targetSdkVersion,
                abi = pickAbi(apk),
                launchComponent = ManifestLauncher.resolve(apk).component
                    ?: pickLaunchComponent(pi.activities, pi.packageName),
                signatures = signatures,
                sizeBytes = apk.length(),
                icon = icon,
            )
        )
    }

    /** 从 zip 里的 `lib/<abi>/` 推断 ABI，并与设备支持列表求交（取设备优先级最高的那个）。 */
    private fun pickAbi(apk: File): String {
        val inApk = runCatching {
            ZipFile(apk).use { zip ->
                zip.entries().asSequence()
                    .mapNotNull { it.name.split('/').takeIf { p -> p.size >= 3 && p[0] == "lib" }?.get(1) }
                    .toSet()
            }
        }.getOrDefault(emptySet())

        if (inApk.isEmpty()) return "no-native"
        val supported = Build.SUPPORTED_ABIS.toList()
        return supported.firstOrNull { it in inApk } ?: inApk.first()
    }

    /**
     * 启动组件选择：
     * 1. 优先取名字里带 `MainActivity` 的导出 Activity（绝大多数应用如此）；
     * 2. 否则取第一个导出 Activity；
     * 3. 再不行取第一个 Activity。
     * 说明：`PackageInfo` 不暴露 intent-filter 详情，这里只能启发式（见 docs/附录B 的已知限制）。
     */
    private fun pickLaunchComponent(activities: Array<ActivityInfo>?, pkg: String): String? {
        if (activities.isNullOrEmpty()) return null
        val exported = activities.filter { it.exported }
        val preferred = exported.firstOrNull { it.name.contains("MainActivity", ignoreCase = true) }
            ?: exported.firstOrNull()
            ?: activities.first()
        return android.content.ComponentName(preferred.packageName, preferred.name).flattenToShortString()
    }

    private fun Drawable.toBitmap(size: Int): Bitmap {
        if (this is BitmapDrawable && bitmap != null) {
            return Bitmap.createScaledBitmap(bitmap, size, size, true)
        }
        val w = intrinsicWidth.takeIf { it > 0 } ?: size
        val h = intrinsicHeight.takeIf { it > 0 } ?: size
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        setBounds(0, 0, canvas.width, canvas.height)
        draw(canvas)
        return Bitmap.createScaledBitmap(bmp, size, size, true)
    }

    companion object {
        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
    }
}
