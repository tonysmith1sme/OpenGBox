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
        Entry("activity", Status.IMPLEMENTED, "engine.systemservice.AmHook", "AM/ATMS 代理 + 槽位路由"),
        Entry("package", Status.MISSING, "-", "GBox 用它伪造 PM 应答；我们目前是自建 GuestPackageManager（非服务层）"),
        Entry("user", Status.MISSING, "-", "多用户/多开查询"),
        Entry("location", Status.MISSING, "-", "位置代理"),
        Entry("notification", Status.IMPLEMENTED, "engine.systemservice.NotificationBridge", "BinderTap + 重发到宿主通知栏"),
        Entry("telephony", Status.MISSING, "-", "设备/运营商信息伪造"),
    )

    fun implemented(): List<Entry> = ENTRIES.filter { it.status == Status.IMPLEMENTED }

    fun missing(): List<Entry> = ENTRIES.filter { it.status == Status.MISSING }

    fun coverage(): Pair<Int, Int> = implemented().size to ENTRIES.size

    fun find(service: String): Entry? = ENTRIES.firstOrNull { it.service == service }

    /** 给设置页/日志用的一行摘要。 */
    fun summary(): String {
        val (done, total) = coverage()
        return "系统服务 Hook：$done/$total（GBox 清单：${ENTRIES.joinToString("/") { it.service }}）"
    }
}
