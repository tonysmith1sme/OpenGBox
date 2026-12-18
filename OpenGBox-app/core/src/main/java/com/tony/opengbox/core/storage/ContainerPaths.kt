package com.tony.opengbox.core.storage

import android.content.Context
import java.io.File

/**
 * 容器目录布局（与 docs/附录B 约定一致），**多开实例各自一份**。
 *
 * ```
 * files/container/
 * ├── users/0/apps.json
 * ├── users/0/apps/<pkg>/{base.apk,icon.png,split-N.apk}          ← 实例 1
 * ├── users/0/apps/<pkg>#2/{…}                                    ← 实例 2
 * ├── users/0/data/<pkg>/{files,cache,databases,external}         ← 实例 1
 * ├── users/0/data/<pkg>#2/{…}                                    ← 实例 2
 * └── users/0/profile.json
 * ```
 *
 * 多开的关键就是"包名相同、目录不同"：guest 始终看到 `/data/data/<pkg>`，
 * 具体落到哪一份由每个实例自己的 native IO 规则决定（规则是按进程下发的）。
 */
class ContainerPaths internal constructor(val root: File) {
    constructor(context: Context) : this(File(context.filesDir, DIR_CONTAINER))

    fun userDir(userId: Int): File = File(root, "users/$userId")

    fun componentStateDir(userId: Int, instanceId: Int): File =
        File(userDir(userId), "component-state/instance-$instanceId")

    fun appsDir(userId: Int): File = File(userDir(userId), "apps")

    fun appDir(userId: Int, packageName: String, instanceId: Int = 1): File =
        File(appsDir(userId), instanceDirName(packageName, instanceId))

    fun apkFile(userId: Int, packageName: String, instanceId: Int = 1): File =
        File(appDir(userId, packageName, instanceId), "base.apk")

    fun iconFile(userId: Int, packageName: String, instanceId: Int = 1): File =
        File(appDir(userId, packageName, instanceId), "icon.png")

    fun dataDir(userId: Int, packageName: String, instanceId: Int = 1): File =
        resolveDataDir(root, userId, instanceDirName(packageName, instanceId))

    fun registryFile(userId: Int): File = File(userDir(userId), "apps.json")

    /** 临时目录：安装时先落在 cache，校验通过后再 mv 到 apps/。 */
    fun stagingDir(context: Context): File = File(context.cacheDir, "staging").apply { mkdirs() }

    /**
     * 实例目录名：`<pkg>` 或 `<pkg>#N`。
     *
     * 包名只允许 `[A-Za-z0-9._]`（避免路径穿越），实例号单独拼接，
     * 因此 `#` 不会出现在用户可控的包名里，目录名天然唯一。
     */
    fun instanceDirName(packageName: String, instanceId: Int = 1): String {
        require(instanceId > 0) { "Invalid instance id" }
        val safe = sanitize(packageName)
        return if (instanceId <= 1) safe else "$safe#$instanceId"
    }

    /**
     * 包名只允许 `[A-Za-z0-9._]`，避免路径穿越（`../`）把文件写到容器根之外。
     * 与 GBox 的做法一致：非法包名直接拒绝安装。
     */
    fun sanitize(packageName: String): String {
        val ok = packageName.length <= 200 &&
            packageName.matches(Regex("[A-Za-z0-9_][A-Za-z0-9._]*"))
        require(ok) { "非法包名: $packageName" }
        return packageName
    }

    companion object {
        /** Preserve existing user-0 data until a coordinated migration is available. */
        fun resolveDataDir(root: File, userId: Int, instanceName: String): File {
            require(userId >= 0) { "Invalid virtual user" }
            require(instanceName.matches(Regex("[A-Za-z0-9_][A-Za-z0-9._]*(#[2-9][0-9]*|#1[0-9]+)?"))) {
                "Invalid instance directory"
            }
            val legacy = File(root, "data/$instanceName")
            return if (userId == DEFAULT_USER_ID && legacy.isDirectory) legacy
            else File(root, "users/$userId/data/$instanceName")
        }

        const val DIR_CONTAINER = "container"
        const val DEFAULT_USER_ID = 0
    }
}
