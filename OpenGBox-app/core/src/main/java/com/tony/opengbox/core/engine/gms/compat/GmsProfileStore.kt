package com.tony.opengbox.core.engine.gms.compat

import com.tony.opengbox.core.engine.model.GmsProfile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * GMS 应答策略持久化（`users/<id>/gms-profile.json`）。
 *
 * 字段对应 [GmsProfile]：报给 guest 的版本号、是否伪装成系统应用、启用的模块。
 */
class GmsProfileStore(private val file: File) {

    fun load(): GmsProfile {
        if (!file.exists()) return GmsProfile()
        return runCatching {
            val o = JSONObject(file.readText())
            val modules = o.optJSONArray("modules")?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }
            } ?: GmsProfile.DEFAULT_MODULES
            GmsProfile(
                reportedVersionCode = o.optLong("reportedVersionCode", GmsProfile().reportedVersionCode),
                reportedVersionName = o.optString("reportedVersionName", GmsProfile().reportedVersionName),
                reportSystemApp = o.optBoolean("reportSystemApp", true),
                enabledModules = modules,
            )
        }.getOrElse { GmsProfile() }
    }

    fun save(profile: GmsProfile) {
        file.parentFile?.mkdirs()
        val json = JSONObject().apply {
            put("reportedVersionCode", profile.reportedVersionCode)
            put("reportedVersionName", profile.reportedVersionName)
            put("reportSystemApp", profile.reportSystemApp)
            put("modules", JSONArray().apply { profile.enabledModules.forEach { put(it) } })
        }
        file.writeText(json.toString())
    }
}
