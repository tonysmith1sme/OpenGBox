package com.tony.opengbox.core.storage

import android.content.Context
import java.io.File

/**
 * 容器目录布局（与 docs/附录B 约定一致）。
 *
 * ```
 * files/container/
 * ├── users/0/apps.json
 * ├── users/0/apps/<pkg>/{base.apk,icon.png}
 * ├── users/0/data/<pkg>/
 * └── users/0/profile.json
 * ```
 */
class ContainerPaths(context: Context) {

    val root: File = File(context.filesDir, DIR_CONTAINER)

    fun userDir(userId: Int): File = File(root, "users/$userId")

    fun appsDir(userId: Int): File = File(userDir(userId), "apps")

    fun appDir(userId: Int, packageName: String): File =
        File(appsDir(userId), sanitize(packageName))

    fun apkFile(userId: Int, packageName: String): File =
        File(appDir(userId, packageName), "base.apk")

    fun iconFile(userId: Int, packageName: String): File =
        File(appDir(userId, packageName), "icon.png")

    fun dataDir(userId: Int, packageName: String): File =
        File(userDir(userId), "data/${sanitize(packageName)}")

    fun registryFile(userId: Int): File = File(userDir(userId), "apps.json")

    /** 临时目录：安装时先落在 cache，校验通过后再 mv 到 apps/。 */
    fun stagingDir(context: Context): File = File(context.cacheDir, "staging").apply { mkdirs() }

    /**
     * 包名只允许 `[A-Za-z0-9._]`，避免路径穿越（`../`）把文件写到容器根之外。
     * 与 GBox 的做法一致：非法包名直接拒绝安装。
     */
    fun sanitize(packageName: String): String {
        val ok = packageName.isNotEmpty() &&
            packageName.length <= 200 &&
            packageName.all { it.isLetterOrDigit() || it == '.' || it == '_' }
        require(ok) { "非法包名: $packageName" }
        return packageName
    }

    companion object {
        const val DIR_CONTAINER = "container"
        const val DEFAULT_USER_ID = 0
    }
}
