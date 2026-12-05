package com.tony.opengbox.core.engine.systemservice

import android.os.IBinder
import android.os.Parcel
import com.tony.opengbox.core.engine.reflect.HiddenApi
import com.tony.opengbox.core.engine.servicehook.BinderTap

/**
 * JobScheduler 应答。
 *
 * 为什么需要：guest 调 `JobScheduler.schedule()` 时，系统会校验调用方包名是否已安装。
 * guest 包只在容器里存在，AMS 认为它没有安装 → 抛 `SecurityException`
 *（"Package com.example not in UID ..."）→ 异常会沿应用代码冒出去，很多应用没 catch 就崩。
 *
 * 做法：把 `jobscheduler` 服务换成 [BinderTap]，对注册类调用直接回"成功"，不真的调度。
 * 容器里本来也不该跑后台任务 —— 宿主有自己的调度器，混进来只会占资源。
 *
 * ## code 表来源
 *
 * Android 14+ 把 `TRANSACTION_*` 常量内联、静态字段删除，反射读不到；
 * Android 15 上 `getTransactionName()` 同样不可用（与通知桥踩的是同一个坑）。
 * 这张表是从设备的 `framework.jar → classes.dex → IJobScheduler$Stub
 * .getDefaultTransactionName()` 反解出来的（`tools/dump_aidl_codes.py`）：
 *
 * ```
 * 1 schedule   2 enqueue   3 scheduleAsPackage   4 cancel   5 cancelAll
 * 6 cancelAllInNamespace  7 getAllPendingJobs    …（共 19 项）
 * ```
 */
class JobSchedulerBridge(private val log: (String) -> Unit = {}) {

    data class Result(val installed: Boolean, val note: String, val methods: Int = 0)

    /** 只拦这几个：注册与取消。查询类（getAllPendingJobs 等）放行给系统。 */
    private val knownCodes = linkedMapOf(
        1 to "schedule",
        2 to "enqueue",
        3 to "scheduleAsPackage",
        4 to "cancel",
        5 to "cancelAll",
    )

    fun install(): Result {
        val serviceManager = HiddenApi.forName("android.os.ServiceManager")
            ?: return Result(false, "找不到 ServiceManager")
        @Suppress("UNCHECKED_CAST")
        val cache = HiddenApi.getStaticObject(serviceManager, "sCache") as? MutableMap<String, Any>
            ?: return Result(false, "sCache 不可用")
        val real = runCatching {
            HiddenApi.method(serviceManager, "getService", String::class.java)
                ?.invoke(null, SERVICE) as? IBinder
        }.getOrNull() ?: return Result(false, "拿不到真实 jobscheduler 服务")

        val codes = LinkedHashMap<Int, String>()
        // 有常量就优先用常量（旧版本），否则用反解表
        val stub = HiddenApi.forName("android.app.job.IJobScheduler\$Stub")
        knownCodes.forEach { (code, name) ->
            val fromField = stub?.let { HiddenApi.getStaticIntUpward(it, "TRANSACTION_$name") }
            codes[fromField ?: code] = name
        }

        val handlers = codes.mapValues { (_, name) ->
            { data: Parcel, reply: Parcel? -> handle(name, data, reply) }
        }
        val tap = BinderTap(real, DESCRIPTOR, handlers, "jobscheduler", log = log)
        cache[SERVICE] = tap
        log("job scheduler 已接管：${codes.values.joinToString(",")}")
        return Result(true, "已接管 ${codes.size} 个 JobScheduler 方法", codes.size)
    }

    /**
     * @return true = 已应答（不转发给系统）；false = 继续转发
     */
    private fun handle(method: String, data: Parcel, reply: Parcel?): Boolean = when (method) {
        // 注册返回 int：JobScheduler.RESULT_SUCCESS = 1
        "schedule", "scheduleAsPackage" -> {
            runCatching {
                reply?.writeNoException()
                reply?.writeInt(RESULT_SUCCESS)
            }
            log("job 已接受（不实际调度）：$method")
            true
        }

        // enqueue 返回 boolean
        "enqueue" -> {
            runCatching {
                reply?.writeNoException()
                reply?.writeInt(1)
            }
            log("job 已接受（enqueue，不实际调度）")
            true
        }

        // 取消返回 void
        "cancel", "cancelAll" -> {
            runCatching { reply?.writeNoException() }
            true
        }

        else -> false
    }

    private companion object {
        const val SERVICE = "jobscheduler"
        const val DESCRIPTOR = "android.app.job.IJobScheduler"

        /** `android.app.job.JobScheduler.RESULT_SUCCESS`。 */
        const val RESULT_SUCCESS = 1
    }
}
