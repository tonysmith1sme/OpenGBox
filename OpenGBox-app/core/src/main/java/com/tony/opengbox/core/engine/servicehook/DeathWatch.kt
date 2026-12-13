package com.tony.opengbox.core.engine.servicehook

import android.os.IBinder
import android.os.Parcel

/**
 * 死亡观察登记表（纯逻辑，可 JVM 单测）。
 *
 * 跨进程 bind 之后，目标进程随时可能被系统杀掉。必须做到两件事：
 * 1. 调用方收到 `ServiceConnection.onServiceDisconnected`（而不是只拿到 `DeadObjectException`）；
 * 2. 主进程中转站丢掉已经死掉的 Agent 缓存，否则下一次 bind 会拿到死 binder。
 *
 * 登记表只存"进程下标 + 目标 + 回调 binder"，不碰系统 API。
 */
class DeathWatchRegistry {

    data class Watch(
        val processIndex: Int,
        val targetPackage: String,
        val className: String?,
        val notifier: IBinder,
    )

    private val watches = ArrayList<Watch>()

    @Synchronized
    fun add(watch: Watch) {
        // Deduplicate one registration, retaining independent callers.
        watches.removeAll {
            it.processIndex == watch.processIndex &&
                it.targetPackage == watch.targetPackage &&
                it.className == watch.className && it.notifier == watch.notifier
        }
        watches += watch
    }

    @Synchronized
    fun remove(processIndex: Int, targetPackage: String, className: String?, notifier: IBinder): Boolean =
        watches.removeAll {
            it.processIndex == processIndex &&
                it.targetPackage == targetPackage &&
                it.className == className && it.notifier == notifier
        }

    /** 进程死亡时取出并清空该进程的所有观察者。 */
    @Synchronized
    fun takeDead(processIndex: Int): List<Watch> {
        val dead = watches.filter { it.processIndex == processIndex }
        watches.removeAll(dead)
        return dead
    }

    @Synchronized
    fun size(): Int = watches.size

    @Synchronized
    fun snapshot(): List<Watch> = watches.toList()
}

/**
 * 调用方进程里的回调 Binder（实现 [CrossProcProtocol.NOTIFIER_DESCRIPTOR]）。
 *
 * 它被当作**普通 binder 参数**写进 WATCH 请求：
 * ```
 * :g3 的 notifier ──(写进 parcel)──▶ 主进程（内核生成代理）──▶ 保存
 *                                  目标进程死亡时反向 transact onDied
 * ```
 * 这就是一次完整的"回调 binder 双向代理"，不依赖任何隐藏 API。
 */
class DeathNotifierBinder(
    private val onDied: (targetPackage: String, className: String?) -> Unit,
) : DescriptorBinder(CrossProcProtocol.NOTIFIER_DESCRIPTOR) {

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != CrossProcProtocol.NOTIFIER_CODE_DIED) return false
        data.enforceInterface(CrossProcProtocol.NOTIFIER_DESCRIPTOR)
        val pkg = data.readString().orEmpty()
        val className = data.readString()
        try {
            onDied(pkg, className)
            reply?.writeNoException()
        } catch (failure: Exception) {
            reply?.writeException(failure)
        }
        return true
    }
}

/** 往 notifier 上发一次"目标已死"（主进程用）。 */
object DeathNotifierCalls {

    fun notifyDied(notifier: IBinder, targetPackage: String, className: String?): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(CrossProcProtocol.NOTIFIER_DESCRIPTOR)
            data.writeString(targetPackage)
            data.writeString(className)
            val ok = notifier.transact(CrossProcProtocol.NOTIFIER_CODE_DIED, data, reply, 0)
            if (ok) reply.readException()
            ok
        } catch (t: Throwable) {
            false
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}
