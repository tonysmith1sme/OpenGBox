package com.tony.opengbox.core.engine.client

import java.io.File

/**
 * guest 的私有存储（M3 的 Java 层部分）。
 *
 * ```
 * files/container/users/<id>/data/<pkg>/
 * ├── files/      ← Context.getFilesDir()
 * ├── cache/      ← Context.getCacheDir()
 * ├── databases/  ← Context.getDatabasePath()
 * ├── app_<name>/ ← Context.getDir()
 * └── external/   ← Context.getExternalFilesDir()
 * ```
 *
 * 说明：这解决了"通过 Context API 访问私有目录"的隔离；
 * 应用如果**写死绝对路径**（`/data/data/<pkg>/…`），仍然需要 native IO 重定向（M3 的 native 部分，
 * 依赖 NDK + ByteHook，见 docs/09）。
 */
class GuestStorage(root: File, packageName: String, instanceId: Int = 1, val userId: Int = 0) {

    /** 多开实例各自一份目录：`<pkg>` 或 `<pkg>#N`。 */
    private val dirName: String = if (instanceId <= 1) packageName else "$packageName#$instanceId"

    val base: File = com.tony.opengbox.core.storage.ContainerPaths.resolveDataDir(root, userId, dirName)
    val files: File = File(base, "files")
    val cache: File = File(base, "cache")
    val databases: File = File(base, "databases")
    val external: File = File(base, "external")

    fun ensure(): GuestStorage {
        // obb / media 也要预建：外部存储重定向规则会把
        // Android/{data,obb,media}/<pkg> 映射到 external/{obb,media}，
        // 目标父目录不存在时 guest 自己的 mkdir 会失败。
        listOf(
            base, files, cache, databases, external,
            File(external, "obb"), File(external, "media"),
        ).forEach { it.mkdirs() }
        return this
    }

    fun dir(name: String): File {
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(base, "app_$safe").apply { mkdirs() }
    }

    fun database(name: String): File =
        File(databases, name).apply { parentFile?.mkdirs() }
}
