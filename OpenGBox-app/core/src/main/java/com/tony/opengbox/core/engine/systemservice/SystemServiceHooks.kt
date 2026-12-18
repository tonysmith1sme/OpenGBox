package com.tony.opengbox.core.engine.systemservice

/**
 * 系统服务 Hook 的**登记表**（对应 GBox `com.vlite.sdk.p000` 里那套按服务名的实现）。
 *
 * 证据（反编译 `.analysis/jadx/.../com/vlite/sdk/p000 下的 java 文件`）：GBox 直接按系统服务名拦截，
 * 出现的名字至少有：`activity`、`package`、`user`、`location`、`notification`、`telephony`。
 * 另外 `systemservice` 包（5 个类）是这些 Hook 的注册入口。
 *
 * 我们已有的实现（R2-R6 陆续落地）：
 * - `activity` → [AmHook]（AM/ATMS 代理，改写 startActivity + 槽位路由）
 * - `notification` → [NotificationBridge]（BinderTap + 重发）
 * - `account` → `engine.gms` 里的账号注入（BinderTap，GBox 的 `accounts` 服务）
 * - GMS broker → `engine/gms/BrokerGateway`
 *
 * 本表把"GBox 有 / 我们有 / 还缺"显式记录下来，作为后续补齐的清单与验收依据。
 */
object SystemServiceHooks {

    enum class Status {
        /** 已实现（本仓库有对应代码）。 */
        IMPLEMENTED,

        /** 只有观察/转发，没有语义改写（风险低，先挂上）。 */
        OBSERVE_ONLY,

        /**
         * 不 hook，直接走宿主真实服务。
         *
         * 对这几类服务来说这才是**正确行为**：容器与宿主共享同一张网卡、同一个蓝牙适配器，
         * 伪造网络/蓝牙状态只会让应用判断错。代价是隔离不彻底（guest 看到的是宿主真实数据），
         * 所以单独列出来，不能算作"已接管"。
         */
        NOT_HOOKED,

        /** 尚未实现。 */
        MISSING,
    }

    data class Entry(
        val service: String,
        val status: Status,
        val owner: String,
        val note: String,
    )

    /** 顺序与 GBox 服务名出现顺序一致，便于逐条对照。 */
    val ENTRIES: List<Entry> = listOf(
        Entry("power", Status.MISSING, "-", "GBox z1：唤醒锁 WorkSource/调用包归因适配；目前仅声明宿主 WAKE_LOCK"),
        Entry("alarm", Status.IMPLEMENTED, "engine.systemservice.GuestAlarmManager", "系统调度与分身回调，Android 14 起按安装逐项取消，登记随宿主进程退出失效"),
        Entry("wifiscanner", Status.MISSING, "-", "GBox 使用独立 IWifiScanner 本地实现；扫描完成/失败回调尚未适配"),
        Entry("activity", Status.IMPLEMENTED, "engine.systemservice.AmHook", "AM/ATMS 代理 + 槽位路由"),
        Entry("package", Status.OBSERVE_ONLY, "engine.systemservice.SystemServiceTapInstaller", "观察层（转发+计数）；语义应答由 GuestPackageManager 负责"),
        Entry("user", Status.OBSERVE_ONLY, "engine.systemservice.SystemServiceTapInstaller", "观察层（多开/多用户查询计数）"),
        Entry("location", Status.IMPLEMENTED, "engine.spoof.LocationSpoofer", "ILocationManager 代理：假坐标 + provider 应答（详见 spoof 包）"),
        Entry("notification", Status.IMPLEMENTED, "engine.systemservice.NotificationBridge", "BinderTap + 重发到宿主通知栏"),
        Entry("telephony", Status.IMPLEMENTED, "engine.spoof.TelephonySpoofer", "ITelephony/IPhoneSubInfo 代理：运营商、IMEI/IMSI/ICCID/手机号"),

        // ---- 以下 7 项：不 hook，走宿主真实服务 ----
        Entry("connectivity", Status.IMPLEMENTED, "engine.spoof.ConnectivitySpoofer", "IConnectivityManager 代理：抹掉 extraInfo(SSID)、收敛网络枚举；在线状态不伪造"),
        Entry("wifi", Status.IMPLEMENTED, "engine.spoof.WifiSpoofer", "IWifiManager 代理：扫描结果/已保存网络返回空（SSID 仍来自宿主）"),
        Entry("bluetooth", Status.IMPLEMENTED, "engine.spoof.BluetoothSpoofer", "IBluetoothManager 代理：已配对/已连接设备返回空（开关状态不伪造）"),
        Entry("appops", Status.NOT_HOOKED, "-", "透传宿主：多数应用不直接调用"),
        Entry("storage", Status.IMPLEMENTED, "engine.spoof.StorageSpoofer", "IStorageStatsManager 代理：按容器配额报容量（StatFs 仍是真实磁盘）"),
        Entry("shortcut", Status.IMPLEMENTED, "engine.spoof.ShortcutSpoofer", "IShortcutService 代理：建快捷方式应答成功、列表返回空"),
        Entry("jobscheduler", Status.IMPLEMENTED, "engine.systemservice.VirtualJobScheduler", "真实系统任务调度，代理组件转发至 guest 服务"),
    )

    fun implemented(): List<Entry> = ENTRIES.filter { it.status == Status.IMPLEMENTED }

    fun missing(): List<Entry> = ENTRIES.filter { it.status == Status.MISSING }

    /** 观察层项（已挂载但无语义改写）。 */
    fun observeOnly(): List<Entry> = ENTRIES.filter { it.status == Status.OBSERVE_ONLY }

    /** 观察层目标服务名（供 [SystemServiceTapInstaller] 使用）。 */
    fun observeTargets(): List<String> = observeOnly().map { it.service }

    /** 明确不 hook、走宿主真实服务的项。 */
    fun notHooked(): List<Entry> = ENTRIES.filter { it.status == Status.NOT_HOOKED }

    /** (已语义实现, 已挂载合计, 总数) */
    fun coverageBreakdown(): Triple<Int, Int, Int> =
        Triple(implemented().size, implemented().size + observeOnly().size, ENTRIES.size)

    /** 兼容旧签名：(已接管 = 语义实现 + 观察层, 总数) */
    fun coverage(): Pair<Int, Int> {
        val (impl, hooked, total) = coverageBreakdown()
        return hooked to total
    }

    fun find(service: String): Entry? = ENTRIES.firstOrNull { it.service == service }

    /** 给设置页/日志用的一行摘要。 */
    fun summary(): String {
        val (done, total) = coverage()
        val passthrough = notHooked().size
        val missingList = missing()
        return buildString {
            append("系统服务 Hook：$done/$total")
            if (passthrough > 0) {
                append(" · 透传宿主 $passthrough 项（")
                append(notHooked().joinToString(",") { it.service })
                append("）")
            }
            if (missingList.isNotEmpty()) {
                append(" · 待实现：")
                append(missingList.joinToString(",") { it.service })
            }
        }
    }
}
