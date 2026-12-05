package com.tony.opengbox.core.engine.systemservice

import android.content.Context
import android.os.IBinder
import com.tony.opengbox.core.engine.reflect.HiddenApi
import com.tony.opengbox.core.engine.servicehook.BinderTap

/**
 * 系统服务的**观察层**挂载器（R9）。
 *
 * 与 GBox 的关系：GBox 在 `p000` 里对 `package`/`user`/`location`/`telephony` 等
 * 服务做**语义改写**；我们第一步只做**观察**（转发 + 计数 + 预留改写点），原因是：
 *
 * 1. 语义改写一旦出错，表现是"应用某个 API 静默失效"，极难定位；
 * 2. 观察层能先把"服务层拦截"这条通路验证通（描述符透传、parcel 原样转发）；
 * 3. 有了计数与日志，才知道哪个服务真的值得改写（而不是照抄 97 个）。
 *
 * 描述符为 null 时，[BinderTap] 会把真实 binder 的描述符透传给客户端，
 * 因此客户端用 `asInterface` 校验不会失败。
 */
class SystemServiceTapInstaller(
    private val context: Context,
    private val log: (String) -> Unit = {},
) {

    data class Result(
        val installed: List<String> = emptyList(),
        val failed: List<String> = emptyList(),
        val note: String = "",
    )

    private val counts = HashMap<String, Int>()
    private val histogram = CodeHistogram()

    /** 已挂载的服务名（进程级）。 */
    private val installed = LinkedHashSet<String>()

    /**
     * 对给定服务挂"观察层"。
     *
     * @param services 例如 ["package", "user", "location", "telephony"]
     */
    fun install(services: List<String> = SystemServiceHooks.observeTargets()): Result {
        val ok = ArrayList<String>(services.size)
        val failed = ArrayList<String>(services.size)

        services.forEach { name ->
            if (name in installed) {
                ok += name
                return@forEach
            }
            val reason = runCatching { installOne(name) }.getOrElse {
                "异常 ${it.javaClass.simpleName}: ${it.message}"
            }
            if (reason == null) {
                installed += name
                ok += name
            } else {
                failed += name
                log("$name 未挂载：$reason")
            }
        }

        val note = "已挂 ${ok.size}/${services.size}（${ok.joinToString(",")}）"
        if (failed.isNotEmpty()) log("SystemServiceTap 失败：${failed.joinToString(",")}")
        log(note)
        return Result(ok, failed, note)
    }

    fun isInstalled(service: String): Boolean = service in installed

    fun callCount(service: String): Int = synchronized(counts) { counts[service] ?: 0 }

    fun totalCalls(): Int = synchronized(counts) { counts.values.sum() }

    /** 观察计数快照（供语义化优先级判断）。 */
    fun snapshot(): Map<String, Int> = synchronized(counts) { counts.toMap() }

    /** 语义化建议（一行文字，设置页/日志用）。 */
    fun recommendation(): String = SemanticPriority.recommend(snapshot())

    /** transaction code 直方图（语义化落点靠它，见 CodeHistogram 注释）。 */
    fun codeHistogram(): CodeHistogram = histogram

    /** 某服务的高频 code 摘要（日志/设置页）。 */
    fun topCodes(service: String, limit: Int = 5): String =
        histogram.top(service, limit).joinToString(",") { "c${it.code}×${it.count}" }
            .ifEmpty { "暂无统计" }

    /** @return null 表示成功，否则是失败原因（真机排查用） */
    private fun installOne(name: String): String? {
        // 不再把 Unsafe 可用性当成硬前提：没有 Unsafe 时 getStaticObject 会走纯反射降级
        val status = HiddenApi.status
        val serviceManager = HiddenApi.forName("android.os.ServiceManager") ?: return "找不到 android.os.ServiceManager"

        @Suppress("UNCHECKED_CAST")
        val cache = HiddenApi.getStaticObject(serviceManager, "sCache") as? MutableMap<String, Any>
            ?: return "拿不到 ServiceManager.sCache"
        // 已经装了语义化代理的服务不要再包观察层：BinderTap 会把 sCache 覆盖成
        // "纯转发到真实 binder"，我们的伪造就全失效了（Play Store 的 query users 就是这样
        // 绕过 user 代理、直接打到系统并收到 MANAGE_USERS 权限错）。
        if (com.tony.opengbox.core.engine.spoof.ServiceBinderSpoofer.isInstalled(name)) {
            return "已有语义代理，跳过观察层"
        }

        val real = runCatching {
            HiddenApi.method(serviceManager, "getService", String::class.java)
                ?.invoke(null, name) as? IBinder
        }.getOrNull() ?: return "getService($name) 返回空"

        val tap = BinderTap(
            real = real,
            descriptor = null, // 透传真实描述符
            handlers = emptyMap(),
            label = name,
            observer = { code ->
                synchronized(counts) { counts[name] = (counts[name] ?: 0) + 1 }
                histogram.record(name, code)
                log("$name ← code=$code")
            },
        )
        cache[name] = tap
        log("观察层已挂载：$name")
        return null
    }
}
