import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\utils\antidetect\AntiDetection.kt'
s = io.open(P, encoding='utf-8').read()

# 1) Config 加 vendor 字段
old_cfg = '''data class AntiDetectConfig(
    val hideHookTraces: Boolean = true,
    val spoofProcSelf: Boolean = false,
    val playIntegrityEmptySnapshot: Boolean = false,
    val forceEnabled: Boolean = false,
) {'''
new_cfg = '''data class AntiDetectConfig(
    val hideHookTraces: Boolean = true,
    val spoofProcSelf: Boolean = false,
    val playIntegrityEmptySnapshot: Boolean = false,
    val forceEnabled: Boolean = false,
    /** 厂商属性伪装档位（见 [VendorProps]）。 */
    val vendor: VendorProfile = VendorProfile.AUTO,
) {'''
assert old_cfg in s
s = s.replace(old_cfg, new_cfg, 1)

# 2) Store 读写带上 vendor
old_get = '''                playIntegrityEmptySnapshot = o.optBoolean("playIntegrityEmptySnapshot", false),
                forceEnabled = o.optBoolean("forceEnabled", false),
            )'''
new_get = '''                playIntegrityEmptySnapshot = o.optBoolean("playIntegrityEmptySnapshot", false),
                forceEnabled = o.optBoolean("forceEnabled", false),
                vendor = runCatching {
                    VendorProfile.valueOf(o.optString("vendor", VendorProfile.AUTO.name))
                }.getOrDefault(VendorProfile.AUTO),
            )'''
assert old_get in s
s = s.replace(old_get, new_get, 1)

old_set = '''            put("forceEnabled", config.forceEnabled)
        }'''
new_set = '''            put("forceEnabled", config.forceEnabled)
            put("vendor", config.vendor.name)
        }'''
assert old_set in s
s = s.replace(old_set, new_set, 1)

# 3) Applier：接入厂商属性
old_apply = '''class AntiDetectApplier(private val log: (String) -> Unit = {}) {

    fun apply(packageName: String, config: AntiDetectConfig, props: Map<String, String> = emptyMap()): Boolean {'''
new_apply = '''class AntiDetectApplier(private val log: (String) -> Unit = {}) {

    /**
     * @param vendorProfile 厂商属性档位；[VendorProfile.AUTO] 时跟随宿主厂商
     * @param props 显式指定的属性覆盖（优先级高于档位预设）
     */
    fun apply(
        packageName: String,
        config: AntiDetectConfig,
        vendorProfile: VendorProfile = config.vendor,
        props: Map<String, String> = emptyMap(),
    ): Boolean {'''
assert old_apply in s
s = s.replace(old_apply, new_apply, 1)

# 4) 属性下发部分：先厂商档位，再显式覆盖
old_props = '''        props.forEach { (k, v) ->
            ok = NativeIo.addNativeProp(k, v) && ok
        }
        if (props.isEmpty()) {
            // 默认屏蔽宿主/容器特征属性（等价 addBlockPropKey）
            ok = NativeIo.addBlockedPropKey("ro.build.selinux") && ok
        }
        return ok'''
new_props = '''        // 厂商属性：成套处理，覆盖本厂商的键、屏蔽其它厂商的键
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
        return ok'''
assert old_props in s
s = s.replace(old_props, new_props, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('AntiDetection: 厂商属性已接入')

# ---------- 5) GuestAppInstance：传档位 ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\client\GuestAppInstance.kt'
s2 = io.open(P2, encoding='utf-8').read()
old_call = '''        val antiStore = AntiDetectStore(host)
        val antiConfig = antiStore.get(app.packageName)
        if (antiConfig.anyEnabled) {
            val ok = AntiDetectApplier { log(it) }.apply(app.packageName, antiConfig)
            log("反检测开关：${if (ok) "已下发" else "降级（native 未就绪）"}")
        }'''
new_call = '''        val antiStore = AntiDetectStore(host)
        val antiConfig = antiStore.get(app.packageName)
        val antiProfile =
            com.tony.opengbox.core.engine.utils.antidetect.AntiDetectTargets
                .profileOf(app.packageName)
        log("反检测档位：$antiProfile（厂商伪装=${antiConfig.vendor.name}）")
        if (antiConfig.anyEnabled) {
            val ok = AntiDetectApplier { log(it) }.apply(app.packageName, antiConfig)
            log("反检测开关：${if (ok) "已下发" else "降级（native 未就绪）"}")
        }'''
assert old_call in s2
s2 = s2.replace(old_call, new_call, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('GuestAppInstance: 档位日志已加入')
