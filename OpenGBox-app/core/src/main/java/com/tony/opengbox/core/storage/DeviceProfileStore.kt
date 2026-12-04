package com.tony.opengbox.core.storage

import android.os.Build
import com.tony.opengbox.core.engine.model.DeviceProfile
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.TimeZone

/**
 * 设备信息模板的持久化（`users/<id>/profile.json`）。
 *
 * 默认模板直接取本机真实值，保证"不伪装"时行为与真实设备一致；
 * 用户切换机型/地区后，再由此注入 guest（Locale 现在生效，`Build.*` 需 native，见 docs/09 M3）。
 */
class DeviceProfileStore(private val file: File) {

    fun load(): DeviceProfile {
        if (!file.exists()) return default()
        return runCatching {
            val o = JSONObject(file.readText())
            DeviceProfile(
                id = o.optString("id", "default"),
                label = o.optString("label", "跟随本机"),
                brand = o.optString("brand", Build.BRAND),
                manufacturer = o.optString("manufacturer", Build.MANUFACTURER),
                model = o.optString("model", Build.MODEL),
                device = o.optString("device", Build.DEVICE),
                sdkInt = o.optInt("sdkInt", Build.VERSION.SDK_INT),
                release = o.optString("release", Build.VERSION.RELEASE),
                locale = o.optString("locale", currentLocaleTag()),
                timezone = o.optString("timezone", TimeZone.getDefault().id),
            )
        }.getOrElse { default() }
    }

    fun save(profile: DeviceProfile) {
        file.parentFile?.mkdirs()
        val json = JSONObject().apply {
            put("id", profile.id)
            put("label", profile.label)
            put("brand", profile.brand)
            put("manufacturer", profile.manufacturer)
            put("model", profile.model)
            put("device", profile.device)
            put("sdkInt", profile.sdkInt)
            put("release", profile.release)
            put("locale", profile.locale)
            put("timezone", profile.timezone)
        }
        file.writeText(json.toString())
    }

    fun default(): DeviceProfile = DeviceProfile(
        id = "default",
        label = "跟随本机",
        brand = Build.BRAND.orEmpty(),
        manufacturer = Build.MANUFACTURER.orEmpty(),
        model = Build.MODEL.orEmpty(),
        device = Build.DEVICE.orEmpty(),
        sdkInt = Build.VERSION.SDK_INT,
        release = Build.VERSION.RELEASE.orEmpty(),
        locale = currentLocaleTag(),
        timezone = TimeZone.getDefault().id,
    )

    private fun currentLocaleTag(): String {
        val l = Locale.getDefault()
        return if (l.country.isBlank()) l.language else "${l.language}-${l.country}"
    }
}
