package com.tony.opengbox.core.engine.context

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

/**
 * 容器内应用的 **动态广播接收器登记表**。
 *
 * 为什么要自己记：guest 的 `registerReceiver` 仍然转给宿主（这样系统广播照常能收到），
 * 但系统**不会**把"发给 guest 组件的广播"送进来 —— 那些广播来自 guest 自己创建的
 * PendingIntent（典型是通知按钮的 action），系统发送时目标组件在系统里并不存在。
 *
 * 所以：登记时把 receiver、筛选条件与它的 Context 记下来；收到"已改写成容器页"的
 * PendingIntent 时，把原 Intent 按筛选条件投递给对应 receiver，
 * 从而在**不打开界面**的情况下完成"后台执行"的语义。
 */
class GuestReceivers(private val log: (String) -> Unit = {}) {

    /** 从 `IntentFilter` 抽出来的纯数据（便于单测；`IntentFilter` 本身是 Android 类）。 */
    data class Spec(
        val actions: Set<String> = emptySet(),
        val schemes: Set<String> = emptySet(),
        val categories: Set<String> = emptySet(),
    ) {
        /** 与 Android 的匹配取向一致：action 必须命中；声明了 scheme 时 data 必须命中。 */
        fun matches(action: String?, scheme: String?): Boolean {
            if (action == null) return false
            // 没有声明 action 的筛选表不做兜底投递（否则任何广播都会打到它）
            if (actions.isEmpty()) return false
            if (action !in actions) return false
            if (schemes.isNotEmpty() && (scheme == null || scheme !in schemes)) return false
            return true
        }

        companion object {
            fun of(filter: IntentFilter): Spec = Spec(
                actions = buildSet {
                    for (i in 0 until filter.countActions()) filter.getAction(i)?.let { add(it) }
                },
                schemes = buildSet {
                    for (i in 0 until filter.countDataSchemes()) filter.getDataScheme(i)?.let { add(it) }
                },
                categories = buildSet {
                    for (i in 0 until filter.countCategories()) filter.getCategory(i)?.let { add(it) }
                },
            )
        }
    }

    private class Entry(
        val receiver: BroadcastReceiver,
        val spec: Spec,
        val filter: IntentFilter,
        /** 回调 `onReceive` 时交给 receiver 的 Context（与系统广播一致，是注册时的那个）。 */
        val context: Context,
        val scheduler: android.os.Handler?,
    )

    private val entries = ArrayList<Entry>()
    private var delivered = 0

    @Synchronized
    fun register(receiver: BroadcastReceiver, filter: IntentFilter?, context: Context, scheduler: android.os.Handler? = null) {
        if (filter == null) return
        val spec = Spec.of(filter)
        entries += Entry(receiver, spec, IntentFilter(filter), context, scheduler)
        log("广播登记：${receiver.javaClass.simpleName} actions=${spec.actions}")
    }

    @Synchronized
    fun unregister(receiver: BroadcastReceiver): Boolean {
        val removed = entries.removeAll { it.receiver === receiver }
        if (removed) log("广播注销：${receiver.javaClass.simpleName}")
        return removed
    }

    @Synchronized
    fun count(): Int = entries.size

    /** 当前所有 receiver 的 action 汇总（诊断用）。 */
    @Synchronized
    fun actionSummary(): String =
        entries.flatMap { it.spec.actions }.distinct().take(10).joinToString(",")

    /**
     * 把 Intent 投递给命中的 receiver。
     *
     * @param onMain 真实广播在主线程回调；调用方通常传 `Handler(Looper.getMainLooper())::post`
     * @return 是否至少命中一个 receiver
     */
    fun deliver(intent: Intent, onMain: (Runnable) -> Unit = {
        android.os.Handler(android.os.Looper.getMainLooper()).post(it)
    }): Boolean {
        // Explicit broadcasts address manifest components, never dynamically
        // registered receiver objects (even when their class/action matches).
        if (intent.component != null) return false
        val snapshot = Intent(intent)
        val action = snapshot.action
        val targets = synchronized(this) {
            entries.filter {
                (snapshot.`package` == null || snapshot.`package` == it.context.packageName) &&
                    it.filter.match(
                        it.context.contentResolver, snapshot, true, "OpenGBoxReceiver",
                    ) >= 0
            }
                .distinctBy { entry ->
                    // Identity, not receiver-defined equals/hashCode, matches
                    // framework receiver dispatcher ownership.
                    entries.indexOfFirst { it.receiver === entry.receiver && it.context === entry.context }
                }
        }
        if (targets.isEmpty()) return false
        var accepted = false
        targets.forEach { entry ->
            val task = Runnable {
                // Like a forgotten framework dispatcher, a removed registration
                // must not receive a callback still waiting in its Handler queue.
                if (!synchronized(this) { entries.any { it === entry } }) return@Runnable
                runCatching { entry.receiver.onReceive(entry.context, Intent(snapshot)) }.onFailure {
                    log(
                        "广播回调异常：${entry.receiver.javaClass.simpleName} " +
                            "${it.javaClass.simpleName}: ${it.message}",
                    )
                }
            }
            if (entry.scheduler != null) {
                if (entry.scheduler.post(task)) accepted = true
                else log("广播调度失败：${entry.receiver.javaClass.simpleName} Handler 已退出")
            } else {
                onMain(task)
                accepted = true
            }
        }
        if (accepted) synchronized(this) { delivered++ }
        log("广播投递：action=${action ?: "(无)"} 命中 ${targets.size} 个 receiver")
        return accepted
    }

    /** 诊断一行。 */
    @Synchronized
    fun describe(): String =
        "广播接收器：登记 ${entries.size} 个（容器内投递 $delivered 次）"
}
