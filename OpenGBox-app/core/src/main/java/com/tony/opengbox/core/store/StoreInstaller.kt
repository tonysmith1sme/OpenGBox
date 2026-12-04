package com.tony.opengbox.core.store

import android.content.Context
import com.tony.opengbox.core.installer.ApkInspector
import com.tony.opengbox.core.installer.InstallOutcome
import com.tony.opengbox.core.installer.InspectResult
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.storage.AppRegistry
import com.tony.opengbox.core.storage.ContainerPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import com.tony.opengbox.core.engine.client.*

/**
 * 把下载好的"包集合"装进容器 —— 关键是 **split APK 与 OBB**。
 *
 * Play 分发的应用很少是单个 APK：
 * - `base.apk` + 若干 `split_config.*.apk`（密度/语言/ABI）；
 * - 大应用还有 OBB。
 *
 * 容器必须把它们**都保存下来**，运行期再由类加载器/Resource 合并（见 `GuestLoader`）。
 * 存储布局：
 * ```
 * apps/<pkg>/base.apk
 * apps/<pkg>/split-0.apk, split-1.apk …
 * data/<pkg>/external/obb/<文件名>.obb      ← 对应 guest 的 /storage/emulated/0/Android/obb/<pkg>
 * ```
 */
class StoreInstaller(
    private val context: Context,
    private val paths: ContainerPaths,
    private val registry: AppRegistry,
    private val inspector: ApkInspector,
) {

    data class Payload(
        val app: StoreApp,
        val base: File,
        val splits: List<File>,
        val obb: List<File>,
    )

    suspend fun install(
        payload: Payload,
        userId: Int = ContainerPaths.DEFAULT_USER_ID,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        if (!payload.base.isFile) return@withContext InstallOutcome.Failure("缺少 base.apk")

        when (val r = inspector.inspect(payload.base)) {
            is InspectResult.Error -> return@withContext InstallOutcome.Failure(r.reason)
            is InspectResult.Ok -> {
                val info = r.info
                // 目录里声明的包名必须与 APK 一致，否则拒绝（防止"装错包"）
                if (payload.app.packageName != info.packageName) {
                    return@withContext InstallOutcome.Failure(
                        "包名不一致：目录=${payload.app.packageName}，APK=${info.packageName}",
                    )
                }
                if (info.minSdk > android.os.Build.VERSION.SDK_INT) {
                    return@withContext InstallOutcome.Failure(
                        "该应用要求 Android ${info.minSdk}，高于当前系统",
                    )
                }
                commit(payload, info.packageName, info, userId)
            }
        }
    }

    private fun commit(
        payload: Payload,
        packageName: String,
        info: com.tony.opengbox.core.installer.ApkInfo,
        userId: Int,
    ): InstallOutcome = runCatching {
        val existing = registry.find(packageName)
        val pkgDir = paths.appDir(userId, packageName).apply { mkdirs() }

        // 1) base
        val baseTarget = paths.apkFile(userId, packageName)
        payload.base.copyTo(baseTarget, overwrite = true)

        // 2) splits：先清掉旧 split，避免"上一版残留"
        pkgDir.listFiles { f -> f.name.startsWith("split-") && f.name.endsWith(".apk") }
            ?.forEach { it.delete() }
        val splitPaths = ArrayList<String>(payload.splits.size)
        payload.splits.forEachIndexed { index, file ->
            val target = File(pkgDir, "split-$index.apk")
            file.copyTo(target, overwrite = true)
            splitPaths += target.absolutePath
        }

        // 3) OBB → guest 的 /storage/emulated/0/Android/obb/<pkg>（native 层已做映射）
        val obbDir = File(paths.dataDir(userId, packageName), "external/obb").apply { mkdirs() }
        payload.obb.forEach { file -> file.copyTo(File(obbDir, file.name), overwrite = true) }

        // 4) 图标
        val iconPath = info.icon?.let { bmp ->
            runCatching {
                val iconFile = paths.iconFile(userId, packageName)
                iconFile.outputStream().use { out -> bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out) }
                iconFile.absolutePath
            }.getOrNull()
        }

        val app = InstalledApp(
            packageName = packageName,
            label = info.label,
            versionName = info.versionName,
            versionCode = info.versionCode,
            userId = userId,
            virtualUid = existing?.virtualUid ?: registry.nextVirtualUid(),
            slot = existing?.slot ?: registry.allocateSlot(),
            abi = info.abi,
            minSdk = info.minSdk,
            targetSdk = info.targetSdk,
            installedAt = System.currentTimeMillis(),
            apkPath = baseTarget.absolutePath,
            iconPath = iconPath,
            launchComponent = info.launchComponent,
            signatures = info.signatures,
            sizeBytes = baseTarget.length() + splitPaths.sumOf { File(it).length() },
            splits = splitPaths,
        )
        registry.upsert(app)
        InstallOutcome.Success(app, reinstalled = existing != null)
    }.getOrElse { t ->
        InstallOutcome.Failure(t.message ?: "安装失败")
    }
}
