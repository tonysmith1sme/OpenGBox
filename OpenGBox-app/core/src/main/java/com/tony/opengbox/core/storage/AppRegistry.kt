package com.tony.opengbox.core.storage

import com.tony.opengbox.core.engine.model.InstalledApp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 容器安装登记表（`users/<id>/apps.json`）。
 *
 * - 写入采用 "tmp → fsync → rename"，避免进程被杀时把登记表写坏（GBox 商业版更新日志 744/749 条踩过这个坑）。
 * - 读取/解析失败时保留原文件并抛出错误，禁止后续写入覆盖为不完整登记表。
 */
class AppRegistry(private val file: File) {

    private val lock = processLocks.computeIfAbsent(file.canonicalPath) { Any() }

    private fun <T> withWriteLock(block: () -> T): T = synchronized(lock) {
        val parent = requireNotNull(file.absoluteFile.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "Cannot create registry directory" }
        // Lock a stable sibling inode; the registry inode is replaced atomically.
        java.io.RandomAccessFile(File(parent, file.name + ".lock"), "rw").use { handle ->
            handle.channel.lock().use { block() }
        }
    }

    fun list(): List<InstalledApp> = synchronized(lock) {
        readSnapshot().apps
    }

    /** 默认实例（instanceId = 1；没有 1 号时返回该包第一个实例）。 */
    fun find(packageName: String): InstalledApp? = synchronized(lock) {
        val apps = readSnapshot().apps
        apps.firstOrNull { it.packageName == packageName && it.instanceId == 1 }
            ?: apps.firstOrNull { it.packageName == packageName }
    }

    /** 指定实例（多开）。 */
    fun find(packageName: String, instanceId: Int): InstalledApp? = synchronized(lock) {
        readSnapshot().apps.firstOrNull {
            it.packageName == packageName && it.instanceId == instanceId
        }
    }

    fun instancesOf(packageName: String): List<InstalledApp> = synchronized(lock) {
        readSnapshot().apps.filter { it.packageName == packageName }.sortedBy { it.instanceId }
    }

    fun upsert(app: InstalledApp) = withWriteLock {
        val apps = readSnapshot().apps.toMutableList()
        val idx = apps.indexOfFirst {
            it.packageName == app.packageName && it.instanceId == app.instanceId
        }
        if (idx >= 0) apps[idx] = app else apps.add(app)
        writeSnapshot(Snapshot(apps))
    }

    /** 删除指定实例（默认实例 1）。 */
    fun remove(packageName: String, instanceId: Int = 1) = withWriteLock {
        val apps = readSnapshot().apps.filterNot {
            it.packageName == packageName && it.instanceId == instanceId
        }
        writeSnapshot(Snapshot(apps))
    }

    /** 下一个可用的实例号（多开时用）。 */
    fun allocateInstanceId(packageName: String): Int = synchronized(lock) {
        val used = readSnapshot().apps
            .filter { it.packageName == packageName }
            .map { it.instanceId }
            .toSet()
        (1..MAX_INSTANCES).firstOrNull { it !in used } ?: error("该应用的多开实例已满（上限 $MAX_INSTANCES）")
    }

    fun nextVirtualUid(): Int = synchronized(lock) {
        val max = readSnapshot().apps.maxOfOrNull { it.virtualUid } ?: (BASE_VIRTUAL_UID - 1)
        max + 1
    }

    /**
     * 分配槽位：优先复用 "偏好槽位"，否则取最小空闲槽位。
     * 与 GBox 一致，槽位上限固定（当前 16），后续接真实容器时可调大。
     */
    fun allocateSlot(preferred: Int? = null): Int = synchronized(lock) {
        val used = readSnapshot().apps.map { it.slot }.toSet()
        if (preferred != null && preferred in 1..MAX_SLOTS && preferred !in used) return preferred
        (1..MAX_SLOTS).firstOrNull { it !in used } ?: error("容器槽位已满（上限 $MAX_SLOTS）")
    }

    private fun readSnapshot(): Snapshot {
        if (!file.exists()) return Snapshot(emptyList())
        // Read failures are not evidence of corrupt JSON. Never quarantine from a reader:
        // another process may still own a valid file, and a subsequent upsert must not
        // replace all existing records with a one-entry snapshot.
        val json = JSONObject(file.readText())
        val arr = json.getJSONArray(KEY_APPS)
        val apps = ArrayList<InstalledApp>(arr.length())
        for (i in 0 until arr.length()) {
            apps.add(fromJson(arr.getJSONObject(i)))
        }
        return Snapshot(apps)
    }
    private fun writeSnapshot(snapshot: Snapshot) {
        file.parentFile?.mkdirs()
        val json = JSONObject().apply {
            put(KEY_SCHEMA, SCHEMA)
            put(KEY_APPS, JSONArray().apply { snapshot.apps.forEach { put(toJson(it)) } })
        }
        val parent = requireNotNull(file.absoluteFile.parentFile)
        val tmp = File.createTempFile(file.name + ".", ".tmp", parent)
        try {
            java.io.FileOutputStream(tmp).use { output ->
                output.write(json.toString().toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            // API26+ supports NIO atomic replacement. Fail without deleting the
            // previous registry if the filesystem cannot provide it.
            java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }
    private fun toJson(app: InstalledApp): JSONObject = JSONObject().apply {
        put("packageName", app.packageName)
        put("label", app.label)
        put("versionName", app.versionName)
        put("versionCode", app.versionCode)
        put("userId", app.userId)
        put("virtualUid", app.virtualUid)
        put("slot", app.slot)
        put("abi", app.abi)
        put("minSdk", app.minSdk)
        put("targetSdk", app.targetSdk)
        put("installedAt", app.installedAt)
        put("apkPath", app.apkPath)
        put("iconPath", app.iconPath ?: JSONObject.NULL)
        put("launchComponent", app.launchComponent ?: JSONObject.NULL)
        put("sizeBytes", app.sizeBytes)
        put("signatures", JSONArray().apply { app.signatures.forEach { put(it) } })
        put("splits", JSONArray().apply { app.splits.forEach { put(it) } })
        put("splitNames", JSONArray().apply { app.splitNames.forEach { put(it) } })
        put("instanceId", app.instanceId)
        put("legacyPreferences", app.legacyPreferences)
    }

    private fun fromJson(o: JSONObject): InstalledApp = InstalledApp(
        packageName = o.getString("packageName"),
        label = o.optString("label"),
        versionName = o.optString("versionName"),
        versionCode = o.optLong("versionCode"),
        userId = o.optInt("userId", 0),
        virtualUid = o.optInt("virtualUid", BASE_VIRTUAL_UID),
        slot = o.optInt("slot", 1),
        abi = o.optString("abi"),
        minSdk = o.optInt("minSdk", 0),
        targetSdk = o.optInt("targetSdk", 0),
        installedAt = o.optLong("installedAt"),
        apkPath = o.optString("apkPath"),
        iconPath = if (o.isNull("iconPath")) null else o.optString("iconPath"),
        launchComponent = if (o.isNull("launchComponent")) null else o.optString("launchComponent"),
        signatures = o.optJSONArray("signatures")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }
        } ?: emptyList(),
        sizeBytes = o.optLong("sizeBytes"),
        splits = o.optJSONArray("splits")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }
        } ?: emptyList(),
        instanceId = o.optInt("instanceId", 1),
        legacyPreferences = o.optInt("userId", 0) == 0 && o.optInt("instanceId", 1) == 1 &&
            o.optBoolean("legacyPreferences", true),
        splitNames = o.optJSONArray("splitNames")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }
        } ?: emptyList(),
    )

    private data class Snapshot(val apps: List<InstalledApp>)

    companion object {
        private val processLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()
        const val SCHEMA = 1
        const val MAX_SLOTS = 100

        /** 同一应用最多几个实例（多开上限）。 */
        const val MAX_INSTANCES = 8
        const val BASE_VIRTUAL_UID = 10_000
        private const val KEY_SCHEMA = "schema"
        private const val KEY_APPS = "apps"
    }
}
