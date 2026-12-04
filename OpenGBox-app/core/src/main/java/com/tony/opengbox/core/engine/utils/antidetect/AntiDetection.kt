package com.tony.opengbox.core.engine.utils.antidetect

import android.content.Context
import android.content.SharedPreferences
import com.tony.opengbox.core.engine.jni.NativeIo
import org.json.JSONObject
import com.tony.opengbox.core.engine.jni.*

/**
 * 反检测配置（照搬 GBox 的开关模型）。
 *
 * 对应 GBox 的 native API（见 docs/03 §5.2 与 §9.12）：
 * - `Native.setHookProcMaps(true)` → [hideHookTraces]
 * - `Native.mapPidSelfFile(name, true)` → [spoofProcSelf]
 * - `Native.addNativeProp(k, v)` / `addBlockedPropKey(k)` → [propertyOverrides]
 * - Play 商店专用：Integrity 返回空快照 → [playIntegrityEmptySnapshot]
 *
 * GBox 是按**包名点名**开启（日志里出现 BPI / db / pwcc / rcbc / hanpass / postbank），
 * 这里保留同样的"点名"语义：[SENSITIVE_KEYWORDS] 命中即自动开启，也可以在应用详情页手动开。
 */
data class AntiDetectConfig(
    val hideHookTraces: Boolean = true,
    val spoofProcSelf: Boolean = false,
    val playIntegrityEmptySnapshot: Boolean = false,
    val forceEnabled: Boolean = false,
) {
    val anyEnabled: Boolean
        get() = hideHookTraces || spoofProcSelf || playIntegrityEmptySnapshot
}

/** 按包持久化的开关。 */
class AntiDetectStore(context: Context) {

    private val sp: SharedPreferences =
        context.getSharedPreferences("opengbox_antidetect", Context.MODE_PRIVATE)

    fun get(packageName: String): AntiDetectConfig {
        val raw = sp.getString(packageName, null) ?: return defaultFor(packageName)
        return runCatching {
            val o = JSONObject(raw)
            AntiDetectConfig(
                hideHookTraces = o.optBoolean("hideHookTraces", true),
                spoofProcSelf = o.optBoolean("spoofProcSelf", false),
                playIntegrityEmptySnapshot = o.optBoolean("playIntegrityEmptySnapshot", false),
                forceEnabled = o.optBoolean("forceEnabled", false),
            )
        }.getOrElse { defaultFor(packageName) }
    }

    fun set(packageName: String, config: AntiDetectConfig) {
        val o = JSONObject().apply {
            put("hideHookTraces", config.hideHookTraces)
            put("spoofProcSelf", config.spoofProcSelf)
            put("playIntegrityEmptySnapshot", config.playIntegrityEmptySnapshot)
            put("forceEnabled", config.forceEnabled)
        }
        sp.edit().putString(packageName, o.toString()).apply()
    }

    private fun defaultFor(packageName: String): AntiDetectConfig {
        val sensitive = AntiDetectTargets.matches(packageName)
        return AntiDetectConfig(
            hideHookTraces = true,
            spoofProcSelf = sensitive,
            playIntegrityEmptySnapshot = false,
            forceEnabled = sensitive,
        )
    }
}

/** GBox 点名的银行/支付类应用关键字（docs/03 §9.12）。 */
object AntiDetectTargets {

    val SENSITIVE_KEYWORDS = listOf(
        "bpi", "pwcc", "dbmobile", "rcbc", "hanpass", "postbank",
        "bank", "pay", "wallet", "secure", "guard",
    )

    fun matches(packageName: String): Boolean {
        val lower = packageName.lowercase()
        return SENSITIVE_KEYWORDS.any { lower.contains(it) }
    }
}

/**
 * 把配置下发给 native（`libopengbox-io.so`）。
 *
 * 未打包 so 时全部返回 false，仅记录日志——与 GBox "Hook 失败即降级"的行为一致。
 */
class AntiDetectApplier(private val log: (String) -> Unit = {}) {

    fun apply(packageName: String, config: AntiDetectConfig, props: Map<String, String> = emptyMap()): Boolean {
        val io = NativeIo.ensureLoaded()
        if (io != NativeIo.Status.LOADED) {
            log("反检测：native 未加载，跳过（$packageName）")
            return false
        }

        var ok = true
        if (config.hideHookTraces) {
            ok = NativeIo.setHookProcMaps(true) && ok
            log("反检测：隐藏 Hook 痕迹")
        }
        if (config.spoofProcSelf) {
            // GBox 的 mapPidSelfFile：逐个伪造 /proc/self 下的文件
            listOf("maps", "status", "cmdline", "smaps", "cgroup").forEach { name ->
                ok = NativeIo.mapPidSelfFile(name, true) && ok
            }
            log("反检测：伪装 /proc/self")
        }
        props.forEach { (k, v) ->
            ok = NativeIo.addNativeProp(k, v) && ok
        }
        if (props.isEmpty()) {
            // 默认屏蔽宿主/容器特征属性（等价 addBlockPropKey）
            ok = NativeIo.addBlockedPropKey("ro.build.selinux") && ok
        }
        return ok
    }
}
