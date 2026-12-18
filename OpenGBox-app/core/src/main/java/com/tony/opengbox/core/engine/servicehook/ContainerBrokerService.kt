package com.tony.opengbox.core.engine.servicehook

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import com.tony.opengbox.core.engine.proxy.SlotProcesses
import java.util.Collections
import com.tony.opengbox.core.engine.proxy.*
import com.tony.opengbox.core.engine.logger.Logger

/**
 * 主进程里的**跨进程 Service 中转站**。
 *
 * 职责：
 * 1. 按目标包名找到它所在的槽位进程；
 * 2. 如果那个进程还没起，就 `bindService(SlotServiceN)` 把它叫起来；
 * 3. 把请求转发给该进程的 [ProcessAgent]，并把拿到的 IBinder 原样回给调用方；
 * 4. **死亡观察**：在 Agent 上 `linkToDeath`，进程一死就丢掉缓存，
 *    并反向通知所有调用方（调用方传进来的 notifier binder，见 [DeathNotifierBinder]）。
 */
class CrossProcessBroker(
    private val context: Context,
    private val log: (String) -> Unit = {},
) : DescriptorBinder(CrossProcProtocol.BROKER_DESCRIPTOR) {

    private val connector = SelfServiceConnector(context)
    private val agents = Collections.synchronizedMap(HashMap<Int, IBinder>())
    private val recipients = Collections.synchronizedMap(HashMap<Int, IBinder.DeathRecipient>())
    private val agentConnections = HashMap<Int, SelfServiceConnector.Result>()
    @Volatile private var closed = false
    private val watchers = DeathWatchRegistry()

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        check(!closed) { "Broker is closed" }
        if (code == CrossProcProtocol.CODE_PING) {
            reply?.writeNoException()
            reply?.writeInt(1)
            return true
        }

        data.enforceInterface(CrossProcProtocol.BROKER_DESCRIPTOR)
        val request = CrossProcProtocol.readRequest(data)
        val engine = com.tony.opengbox.core.ContainerEngine.get(context)
        val target = request.target(engine)
        if (target == null) {
            reply?.writeNoException()
            reply?.writeInt(0)
            return true
        }
        val opening = code == CrossProcProtocol.CODE_BIND || code == CrossProcProtocol.CODE_START
        if ((opening || code == CrossProcProtocol.CODE_STOP) && !request.matchesService(engine, target)) {
            reply?.writeNoException()
            reply?.writeInt(0)
            return true
        }
        val slotKey = request.slotKey(target)
        val processIndex = (if (opening) engine.processSlots.assignExclusive(
            slotKey, SlotProcesses.indexForInstance(target.instanceId),
        ) else engine.processSlots.indexOf(slotKey)) ?: run {
            reply?.writeNoException()
            reply?.writeInt(0)
            return true
        }
        log("broker code=$code ${request.callerPackage} → ${request.targetPackage} (:g$processIndex)")

        // 死亡观察登记（携带调用方进程里的回调 binder）
        if (code == CrossProcProtocol.CODE_WATCH || code == CrossProcProtocol.CODE_UNWATCH) {
            if (code == CrossProcProtocol.CODE_UNWATCH) {
                watchers.remove(processIndex, request.targetPackage, request.className, requireNotNull(data.readStrongBinder()))
                reply?.writeNoException()
                reply?.writeInt(1)
                return true
            }
            val notifier = runCatching { data.readStrongBinder() }.getOrNull()
            if (notifier == null) {
                log("broker: WATCH 缺少 notifier binder")
                reply?.writeNoException()
                reply?.writeInt(0)
                return true
            }
            synchronized(agents) {
            check(!closed) { "Broker is closed" }
            watchers.add(
                DeathWatchRegistry.Watch(
                    processIndex = processIndex,
                    targetPackage = request.targetPackage,
                    className = request.className,
                    notifier = notifier,
                ),
            )
            }
            log("broker: 已登记死亡观察 → ${request.targetPackage}/${request.className}")
            reply?.writeNoException()
            reply?.writeInt(1)
            return true
        }

        // A late stop/unbind must never wake a process with no active service.
        val agent = if (opening) agentFor(processIndex) else agents[processIndex]?.takeIf { it.isBinderAlive }
        if (agent == null) {
            log("broker: 无法连接 :g$processIndex")
            when (code) {
                CrossProcProtocol.CODE_BIND -> BinderCall.writeBinderResult(reply ?: return true, null)
                else -> {
                    reply?.writeNoException()
                    reply?.writeInt(0)
                }
            }
            return true
        }

        when (code) {
            CrossProcProtocol.CODE_BIND -> {
                val binder = BinderCall.transactBinder(
                    agent,
                    CrossProcProtocol.AGENT_DESCRIPTOR,
                    CrossProcProtocol.CODE_BIND,
                ) { CrossProcProtocol.writePayload(it, request) }
                BinderCall.writeBinderResult(reply ?: return true, binder)
                log("broker: bind 结果 binder=${binder != null}")
                return true
            }

            CrossProcProtocol.CODE_UNBIND -> {
                val ok = BinderCall.transactVoid(
                    agent,
                    CrossProcProtocol.AGENT_DESCRIPTOR,
                    CrossProcProtocol.CODE_UNBIND,
                ) { CrossProcProtocol.writePayload(it, request) }
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
                return true
            }

            CrossProcProtocol.CODE_START, CrossProcProtocol.CODE_STOP -> {
                val ok = BinderCall.transactVoid(
                    agent,
                    CrossProcProtocol.AGENT_DESCRIPTOR,
                    code,
                ) { CrossProcProtocol.writePayload(it, request) }
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
                return true
            }
        }

        reply?.writeNoException()
        reply?.writeInt(0)
        return true
    }

    /** 拿到某个进程的 Agent（没有就把该进程叫起来），并挂上死亡观察。 */
    private fun agentFor(processIndex: Int): IBinder? {
        synchronized(agents) {
            if (closed) return null
            agents[processIndex]?.let { if (it.pingBinder()) return it }
            val previous = agents.remove(processIndex)
            agentConnections.remove(processIndex)?.close()
            recipients.remove(processIndex)?.let { recipient ->
                previous?.let { runCatching { it.unlinkToDeath(recipient, 0) } }
            }
        }

        val component = ComponentName(context.packageName, SlotProcesses.serviceClassName(processIndex))
        val result = connector.bindAndWait(component)
        val binder = result.binder
        if (binder == null) {
            log("broker: 连接 :g$processIndex 失败：${result.note}")
            return null
        }
        synchronized(agents) {
            if (closed) {
                result.close()
                return null
            }
            agents[processIndex]?.let {
                if (it.pingBinder()) {
                    result.close()
                    return it
                }
            }
            if (!watchAgent(processIndex, binder)) {
                result.close()
                return null
            }
            agentConnections.remove(processIndex)?.close()
            agentConnections[processIndex] = result
            agents[processIndex] = binder
        }
        log("broker: 已连接 :g$processIndex（$component）")
        return binder
    }


    private fun watchAgent(processIndex: Int, binder: IBinder): Boolean {
        // Called with agents monitor held; death dispatch cannot observe a
        // partially published cache/recipient pair.
        recipients.remove(processIndex)?.let { previous ->
            agents[processIndex]?.let { runCatching { it.unlinkToDeath(previous, 0) } }
        }
        val recipient = IBinder.DeathRecipient {
            onAgentDied(processIndex, binder)
        }
        return try {
            binder.linkToDeath(recipient, 0)
            if (!binder.pingBinder()) {
                runCatching { binder.unlinkToDeath(recipient, 0) }
                false
            } else {
                recipients[processIndex] = recipient
                true
            }
        } catch (failure: Throwable) {
            log("broker: linkToDeath 失败（:g$processIndex）：${failure.javaClass.simpleName}")
            false
        }
    }

    /**
     * 目标进程死亡：
     * 1. 丢掉 Agent 与死亡回调（下次 bind 会重新拉起进程）；
     * 2. 反向通知所有登记过的调用方，让它们收到 `onServiceDisconnected`。
     */
    private fun onAgentDied(processIndex: Int, deadBinder: IBinder) {
        val dead = synchronized(agents) {
            // A delayed death from an old connection must not evict its replacement.
            if (agents[processIndex] !== deadBinder) return
            agents.remove(processIndex)
            agentConnections.remove(processIndex)?.close()
            recipients.remove(processIndex)
            watchers.takeDead(processIndex)
        }
        log("broker: :g$processIndex 已死亡，通知 ${dead.size} 个调用方")
        dead.forEach { watch ->
            val ok = DeathNotifierCalls.notifyDied(watch.notifier, watch.targetPackage, watch.className)
            log("broker: 通知 ${watch.targetPackage}/${watch.className} → ok=$ok")
        }
    }

    fun watcherCount(): Int = watchers.size()

    fun close() {
        val connections = synchronized(agents) {
            if (closed) return
            closed = true
            agents.forEach { (index, binder) ->
                recipients[index]?.let { runCatching { binder.unlinkToDeath(it, 0) } }
                watchers.takeDead(index)
            }
            agents.clear()
            recipients.clear()
            watchers.snapshot().map { it.processIndex }.distinct().forEach { watchers.takeDead(it) }
            agentConnections.values.toList().also { agentConnections.clear() }
        }
        connections.forEach { it.close() }
    }
}

/** 主进程里的 Broker Service（无 `android:process`，即主进程）。 */
class ContainerBrokerService : Service() {
    private var broker: CrossProcessBroker? = null
    override fun onBind(intent: Intent?): IBinder {
        broker?.let { return it }
        val ctx = applicationContext
        Logger.i("broker service bound (main process)")
        return CrossProcessBroker(
            context = ctx,
            log = { Logger.i("broker: $it") },
        ).also { broker = it }
    }

    override fun onDestroy() {
        broker?.close()
        broker = null
        super.onDestroy()
    }
}
