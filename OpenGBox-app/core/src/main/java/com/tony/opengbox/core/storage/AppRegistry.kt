package com.tony.opengbox.core.storage

import com.tony.opengbox.core.model.InstalledApp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 容器安装登记表（`users/<id>/apps.json`）。
 *
 * - 写入采用 "tmp → fsync → rename"，避免进程被杀时把登记表写坏（GBox 商业版更新日志 744/749 条踩过这个坑）。
 * - 读失败时返回空表，并把坏文件改名备份，避免一次损坏导致应用永久打不开。
 */
class AppRegistry(private val file: File) {

    private val lock = Any()

    fun list(): List<InstalledApp> = synchronized(lock) {
        readSnapshot().apps
    }

    fun find(packageName: String): InstalledApp? = synchronized(lock) {
        readSnapshot().apps.firstOrNull { it.packageName == packageName }
    }

    fun upsert(app: InstalledApp) = synchronized(lock) {
        val apps = readSnapshot().apps.toMutableList()
        val idx = apps.indexOfFirst { it.packageName == app.packageName }
        if (idx >= 0) apps[idx] = app else apps.add(app)
        writeSnapshot(Snapshot(apps))
    }

    fun remove(packageName: String) = synchronized(lock) {
        val apps = readSnapshot().apps.filterNot { it.packageName == packageName }
        writeSnapshot(Snapshot(apps))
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
        return runCatching {
            val json = JSONObject(file.readText())
            val arr = json.optJSONArray(KEY_APPS) ?: JSONArray()
            val apps = ArrayList<InstalledApp>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { apps.add(fromJson(it)) }
            }
            Snapshot(apps)
        }.getOrElse {
            runCatching { file.renameTo(File(file.parentFile, file.name + ".broken")) }
            Snapshot(emptyList())
        }
    }

    private fun writeSnapshot(snapshot: Snapshot) {
        file.parentFile?.mkdirs()
        val json = JSONObject().apply {
            put(KEY_SCHEMA, SCHEMA)
            put(KEY_APPS, JSONArray().apply { snapshot.apps.forEach { put(toJson(it)) } })
        }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.toString())
        // 先落盘再改名，尽量保证 rename 的原子性语义
        runCatching { java.io.FileOutputStream(tmp, true).use { it.fd.sync() } }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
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
    )

    private data class Snapshot(val apps: List<InstalledApp>)

    companion object {
        const val SCHEMA = 1
        const val MAX_SLOTS = 16
        const val BASE_VIRTUAL_UID = 10_000
        private const val KEY_SCHEMA = "schema"
        private const val KEY_APPS = "apps"
    }
}
