package com.tony.opengbox.core.engine.servicehook

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.RemoteException
import java.io.FileDescriptor
import java.util.Collections
import com.tony.opengbox.core.engine.gms.proxy.*
import com.tony.opengbox.core.engine.trace.*
import com.tony.opengbox.core.engine.trace.*
import com.tony.opengbox.core.engine.trace.*
import com.tony.opengbox.core.engine.trace.*

/**
 * 容器内 Binder 身份的进出两个方向。
 *
 * 出站：见 [RewritingBinder]/[ParcelRewriter]；入站：见 [IdentityScope]。
 */
object IdentityScope {

    /** 当前线程的调用方身份（非 transaction 线程时等于本进程自己）。 */
    fun current(): BinderIdentity {
        val token = Binder.clearCallingIdentity()
        Binder.restoreCallingIdentity(token)
        return BinderIdentity.fromToken(token)
    }

    /**
     * 在本线程把"当前调用方"临时换成 [identity]。
     *
     * 用于 host 作为服务端被 guest 调用时（例如我们的 [IntegrityStubBinder]）：
     * 放行前把身份换成 guest 的 `uid<<32|pid`，这样这段代码里任何
     * `Binder.getCallingUid()/getCallingPid()`（含我们自己的策略判断、日志、
     * 以及再往下调用的框架方法）看到的是 guest，而不是宿主。
     */
    fun <T> runAs(identity: BinderIdentity, block: () -> T): T {
        val previous = Binder.clearCallingIdentity()
        Binder.restoreCallingIdentity(identity.token)
        return try {
            block()
        } finally {
            Binder.restoreCallingIdentity(previous)
        }
    }
}

/** 把 [RewritePlan] 落到真实 `Parcel` 上。 */
object ParcelPatch {

    /**
     * 原位写入。
     *
     * 之所以能"原位"：int32 定长；String16 只要字符数不变，字节布局（长度 + 字符 + 终止符 + 对齐）
     * 完全相同，所以 `writeString` 覆盖回去是安全的。
     *
     * @return 是否真的改了东西
     */
    fun apply(data: Parcel, plan: RewritePlan): Boolean {
        if (plan.isEmpty) return false
        plan.ints.forEach {
            data.setDataPosition(it.offset)
            data.writeInt(it.to)
        }
        plan.strings.forEach {
            data.setDataPosition(it.offset)
            data.writeString(it.to)
        }
        data.setDataPosition(0)
        return true
    }
}

/**
 * 透传型 Binder 包装：转发出站 transaction 前按 [rules] 自洽化调用方身份。
 *
 * 这是 `-7 APP_UID_MISMATCH` 一类的对症处理：guest 告诉 SDK"我是 uid=X / 包名=Y"，
 * 而内核给我们盖的是宿主 uid、Play 商店按 uid 反查也是宿主包名；把请求体改成后者
 * 才能让"声明"和"事实"一致。
 */
class RewritingBinder(
    private val real: IBinder,
    private val rules: RewriteRules,
    private val label: String,
    private val sink: TraceSink? = null,
    private val log: (String) -> Unit = {},
) : IBinder {

    private val rewriter = ParcelRewriter()

    override fun getInterfaceDescriptor(): String? =
        runCatching { real.interfaceDescriptor }.getOrNull()

    override fun queryLocalInterface(descriptor: String): IInterface? = null

    override fun isBinderAlive(): Boolean = runCatching { real.isBinderAlive }.getOrDefault(false)

    override fun pingBinder(): Boolean = runCatching { real.pingBinder() }.getOrDefault(false)

    override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
        runCatching { real.linkToDeath(recipient, flags) }
    }

    override fun unlinkToDeath(recipient: IBinder.DeathRecipient, flags: Int): Boolean =
        runCatching { real.unlinkToDeath(recipient, flags) }.getOrDefault(false)

    override fun dump(fd: FileDescriptor, args: Array<out String>?) {
        runCatching { real.dump(fd, args) }
    }

    override fun dumpAsync(fd: FileDescriptor, args: Array<out String>?) {
        runCatching { real.dumpAsync(fd, args) }
    }

    override fun transact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        rewrite(code, data)
        return real.transact(code, data, reply, flags)
    }

    private fun rewrite(code: Int, data: Parcel) {
        if (rules.isEmpty) return
        val bytes = runCatching { data.marshall() }.getOrNull() ?: run {
            sink?.write("… $label code=$code 无法 marshall（含 FD？），跳过身份改写")
            return
        }
        val plan = rewriter.plan(bytes, rules)
        if (plan.isEmpty) {
            if (!bytes.isEmpty()) log("$label code=$code 无需改写（size=${bytes.size}）")
            return
        }
        ParcelPatch.apply(data, plan)
        log("$label code=$code 身份改写：${plan.describe()}")
        sink?.write("≠ $label code=$code ${plan.describe()}")
    }
}

/**
 * 直通模式的"中间人"：容器自己绑定真实服务，再把一层 [RewritingBinder] 交给 guest。
 *
 * 为什么必须自己 bind：只有拿到真实 Binder 我们才能在 `transact` 前改写入参。
 * 若直接把 guest 的 `ServiceConnection` 交给系统，容器就完全失去了干预点。
 */
class IntegrityForwarder(
    private val context: Context,
    private val manager: IntegrityManager,
    private val sink: TraceSink? = null,
    private val log: (String) -> Unit = {},
) {

    private val appContext = context.applicationContext
    private val bridges = Collections.synchronizedMap(HashMap<ServiceConnection, ServiceConnection>())

    fun bind(
        intent: Intent,
        flags: Int,
        guestConnection: ServiceConnection,
        guestPackage: String,
    ): Boolean {
        val rules = manager.rewriteRulesFor(guestPackage)
        val realIntent = Intent(intent)
        val bridge = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service == null) {
                    log("forward: ${realIntent.action} 返回空 Binder")
                    guestConnection.onServiceConnected(name, null)
                    return
                }
                val desc = runCatching { service.interfaceDescriptor }.getOrNull()
                log("forward: 已连上 ${realIntent.action} desc=$desc")
                val wrapped = RewritingBinder(service, rules, realIntent.action ?: desc ?: "binder", sink, log)
                guestConnection.onServiceConnected(name, wrapped)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                guestConnection.onServiceDisconnected(name)
            }

            override fun onBindingDied(name: ComponentName?) {
                runCatching { guestConnection.onBindingDied(name) }
            }
        }
        return runCatching {
            val ok = appContext.bindService(realIntent, bridge, flags)
            if (ok) {
                bridges[guestConnection] = bridge
            } else {
                log("forward: bindService 被拒绝（${realIntent.action}）")
            }
            ok
        }.getOrElse {
            log("forward: bindService 异常 ${it.javaClass.simpleName}: ${it.message}")
            false
        }
    }

    fun unbind(guestConnection: ServiceConnection): Boolean {
        val bridge = bridges.remove(guestConnection) ?: return false
        return runCatching {
            appContext.unbindService(bridge)
            true
        }.getOrDefault(false)
    }
}
