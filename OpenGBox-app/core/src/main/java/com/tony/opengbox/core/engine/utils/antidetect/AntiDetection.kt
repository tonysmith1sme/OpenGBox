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
    /** 厂商属性伪装档位（见 [VendorProps]）。 */
    val vendor: VendorProfile = VendorProfile.AUTO,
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
                vendor = runCatching {
                    VendorProfile.valueOf(o.optString("vendor", VendorProfile.AUTO.name))
                }.getOrDefault(VendorProfile.AUTO),
            )
        }.getOrElse { defaultFor(packageName) }
    }

    fun set(packageName: String, config: AntiDetectConfig) {
        val o = JSONObject().apply {
            put("hideHookTraces", config.hideHookTraces)
            put("spoofProcSelf", config.spoofProcSelf)
            put("playIntegrityEmptySnapshot", config.playIntegrityEmptySnapshot)
            put("forceEnabled", config.forceEnabled)
            put("vendor", config.vendor.name)
        }
        sp.edit().putString(packageName, o.toString()).apply()
    }

    private fun defaultFor(packageName: String): AntiDetectConfig =
        AntiDetectTargets.configFor(AntiDetectTargets.profileOf(packageName))
}

/** GBox 点名的银行/支付类应用关键字（docs/03 §9.12）。 */
object AntiDetectTargets {

    /** 档位名。 */
    const val BANK = "bank"
    const val GAME = "game"
    const val SOCIAL = "social"
    const val DEFAULT = "default"

    /**
     * GBox 在 `client/k.java` 里逐条 `equals` 的包名（工程里唯一明文可见的那批）。
     *
     * 精确匹配优先于关键字匹配 —— 这些包的风控最具体，不该靠"名字里含 bank"去猜。
     */
    val EXACT: Map<String, String> = mapOf(
        // 银行 / 汇款
        "com.indivara.bpi" to BANK,
        "com.rcbc.mobilebanking" to BANK,
        "com.db.pwcc.dbmobile" to BANK,
        "de.postbank.bestsign" to BANK,
        "com.hanpass.remittance" to BANK,
        // 社交
        "com.facebook.katana" to SOCIAL,
        "com.facebook.orca" to SOCIAL,
        // 带反作弊的游戏
        "com.funtomic.matchmasters" to GAME,
    )

    /** 关键字兜底（名字里带这些就按对应档位处理）。 */
    private val KEYWORDS: List<Pair<String, String>> = listOf(
        "bpi" to BANK, "pwcc" to BANK, "dbmobile" to BANK, "rcbc" to BANK,
        "hanpass" to BANK, "postbank" to BANK,
        "bank" to BANK, "pay" to BANK, "wallet" to BANK, "remittance" to BANK,
        "facebook" to SOCIAL, "instagram" to SOCIAL, "whatsapp" to SOCIAL,
        "game" to GAME, "match" to GAME,
    )

    /** 兼容旧接口：是否属于敏感包。 */
    fun matches(packageName: String): Boolean = profileOf(packageName) != DEFAULT

    /** 该包属于哪个档位。 */
    fun profileOf(packageName: String): String {
        EXACT[packageName]?.let { return it }
        val lower = packageName.lowercase()
        KEYWORDS.firstOrNull { lower.contains(it.first) }?.let { return it.second }
        return DEFAULT
    }

    /** 档位 → 开关组合。 */
    fun configFor(profile: String): AntiDetectConfig = when (profile) {
        // 银行：全开，包括 Play 商店空快照（它们常查 Integrity）
        BANK -> AntiDetectConfig(
            hideHookTraces = true,
            spoofProcSelf = true,
            playIntegrityEmptySnapshot = true,
            forceEnabled = true,
        )

        GAME -> AntiDetectConfig(
            hideHookTraces = true,
            spoofProcSelf = true,
            playIntegrityEmptySnapshot = false,
            forceEnabled = true,
        )

        SOCIAL -> AntiDetectConfig(
            hideHookTraces = true,
            spoofProcSelf = true,
            playIntegrityEmptySnapshot = false,
            forceEnabled = false,
        )

        else -> AntiDetectConfig(
            hideHookTraces = true,
            spoofProcSelf = false,
            playIntegrityEmptySnapshot = false,
            forceEnabled = false,
        )
    }
}

/**
 * 把配置下发给 native（`libopengbox-io.so`）。
 *
 * 未打包 so 时全部返回 false，仅记录日志——与 GBox "Hook 失败即降级"的行为一致。
 */
class AntiDetectApplier(private val log: (String) -> Unit = {}) {

    /**
     * @param vendorProfile 厂商属性档位；[VendorProfile.AUTO] 时跟随宿主厂商
     * @param props 显式指定的属性覆盖（优先级高于档位预设）
     */
    fun apply(
        packageName: String,
        config: AntiDetectConfig,
        vendorProfile: VendorProfile = config.vendor,
        props: Map<String, String> = emptyMap(),
    ): Boolean {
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
        // 厂商属性：成套处理，覆盖本厂商的键、屏蔽其它厂商的键
        val vendor = VendorProps.resolve(
            profile = vendorProfile,
            hostManufacturer = android.os.Build.MANUFACTURER ?: "",
            hostBrand = android.os.Build.BRAND ?: "",
        )
        vendor.overrides.forEach { (k, v) ->
            val done = NativeIo.addNativeProp(k, v)
            ok = done && ok
            if (!done) log("厂商属性：覆盖 $k 失败")
        }
        vendor.blockedKeys.forEach { k ->
            val done = NativeIo.addBlockedPropKey(k)
            ok = done && ok
        }
        log(
            "厂商属性：${vendor.note}（覆盖 ${vendor.overrides.size} 项，" +
                "屏蔽 ${vendor.blockedKeys.size} 项，档位=${vendor.effective.name}）",
        )

        // 显式覆盖优先级最高
        props.forEach { (k, v) ->
            ok = NativeIo.addNativeProp(k, v) && ok
        }
        // 容器/宿主特征属性始终屏蔽（等价 GBox 的 addBlockPropKey）
        ok = NativeIo.addBlockedPropKey("ro.build.selinux") && ok

        // /proc/self/cmdline：真实值是宿主进程名，会直接暴露容器
        NativeIo.setFakeCmdline(packageName)

        // frida 痕迹隐藏（GBox 的 setFidaHookEnabled）：bank 档位与 forceEnabled 时开
        if (config.forceEnabled) {
            NativeIo.setFridaHide(true)
            log("反检测：frida 痕迹隐藏已开启")
        }
        return ok
    }
}
