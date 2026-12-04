package com.tony.opengbox.core.engine.gms.proxy

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import com.tony.opengbox.core.engine.utils.antidetect.AntiDetectStore
import com.tony.opengbox.core.engine.gms.BrokerRoute
import com.tony.opengbox.core.engine.gms.BrokerTable
import com.tony.opengbox.core.engine.gms.GmsBrokerStub
import com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel
import java.util.Collections
import com.tony.opengbox.core.engine.servicehook.*
import com.tony.opengbox.core.engine.trace.*

/**
 * 拦截 guest 对完整性服务的 `bindService`（T2.5.3 + 照搬 GBox 的处理方式）。
 *
 * 覆盖三类：
 * 1. **Play Integrity / SafetyNet**：按策略回包（直通 / 远程代签 / 本地桩）；
 * 2. **DroidGuard**：GBox 的处理是——Play 商店的 `play_verdict_registry` / `pia_express` 两条 flow
 *    直接返回**空快照**（`new byte[0]`），其它调用走云机。这里在容器层等价实现；
 * 3. **GMS broker**（`IGmsServiceBroker`）：SafetyNet/DroidGuard/Auth 真正绑的都是它，
 *    由 [GmsBrokerStub] 在其 `getService` 层换句柄。
 *
 * 直通模式（PASSTHROUGH）在开启身份改写时**不是"不接管"**：容器自己 bind 真实服务，
 * 把 [RewritingBinder] 交给 guest，从而在 `transact` 前改写调用方身份（见 [IntegrityForwarder]）。
 */
class IntegrityBindInterceptor(
    private val context: Context,
    private val manager: IntegrityManager,
    private val antiDetectStore: AntiDetectStore? = null,
    private val sink: TraceSink? = null,
    private val log: (String) -> Unit,
) {

    private val main = Handler(Looper.getMainLooper())
    private val connections = Collections.synchronizedSet(HashSet<ServiceConnection>())
    private val forwarder = IntegrityForwarder(
        context = context,
        manager = manager,
        sink = sink,
        log = log,
    )

    /** @return true 表示已被接管（调用方不需要再走系统 bindService）。 */
    fun intercept(
        intent: Intent?,
        conn: ServiceConnection?,
        context: Context,
        guestPackage: String,
        flags: Int = Context.BIND_AUTO_CREATE,
    ): Boolean {
        val action = intent?.action ?: intent?.component?.className ?: return false
        val api = ACTION_TO_API[action] ?: return false
        val strategy = manager.settings.strategy
        val anti = antiDetectStore?.get(guestPackage)

        val emptySnapshot = api == IntegrityApi.DROIDGUARD &&
            anti?.playIntegrityEmptySnapshot == true &&
            guestPackage == PLAY_STORE_PACKAGE

        val rules = manager.rewriteRulesFor(guestPackage)

        // 直通 + 不需要空快照 + 没有改写规则 → 完全不接管（最稳的路径）
        if (strategy == IntegrityStrategy.PASSTHROUGH && !emptySnapshot && rules.isEmpty) {
            android.util.Log.i("OpenGBoxTrace", "bind pass-through（不改写） action=$action pkg=$guestPackage")
            return false
        }

        // 直通但要改写身份 → 容器自己做中间人
        if (strategy == IntegrityStrategy.PASSTHROUGH && !emptySnapshot) {
            log("bindService $action（直通 + 身份改写）")
            android.util.Log.i("OpenGBoxTrace", "bind forwarded action=$action pkg=$guestPackage rules=${rules.intRules}${rules.stringRules}")
            if (conn == null || intent == null) return false
            return forwarder.bind(intent, flags, conn, guestPackage)
        }

        log("bindService $action（策略：${strategy.id}${if (emptySnapshot) "，空快照" else ""}）")
        android.util.Log.i(
            "OpenGBoxTrace",
            "bind intercepted action=$action pkg=$guestPackage strategy=${strategy.id}",
        )

        val binder = stubFor(api, action, guestPackage, emptySnapshot)
        val component = ComponentName(GMS_PACKAGE, STUB_COMPONENT)
        conn?.let {
            connections += it
            main.post { runCatching { it.onServiceConnected(component, binder) } }
        }
        return true
    }

    /** 给 broker 网关用：按路由返回容器桩 binder。 */
    fun stubForRoute(route: BrokerRoute, serviceName: String, guestPackage: String): IBinder? {
        if (manager.settings.strategy == IntegrityStrategy.PASSTHROUGH) return null
        val api = when (route) {
            BrokerRoute.INTEGRITY -> IntegrityApi.PLAY_INTEGRITY
            BrokerRoute.SAFETYNET -> IntegrityApi.SAFETYNET
            BrokerRoute.DROIDGUARD -> IntegrityApi.DROIDGUARD
            BrokerRoute.AUTH, BrokerRoute.NONE -> return null
        }
        log("broker → 容器桩：$serviceName（${api.label}）")
        return stubFor(api, serviceName, guestPackage, emptySnapshot = route == BrokerRoute.DROIDGUARD)
    }

    private fun stubFor(
        api: IntegrityApi,
        action: String,
        guestPackage: String,
        emptySnapshot: Boolean,
    ): IBinder = if (api == IntegrityApi.GMS_BROKER) {
        // broker 是"取服务"的入口：应答里再返回各业务桩
        GmsBrokerStub(log) { route, serviceName -> stubForRoute(route, serviceName, guestPackage) }
    } else {
        IntegrityStubBinder(
            api = api,
            action = action,
            manager = manager,
            guestPackage = guestPackage,
            emptySnapshot = emptySnapshot,
            sink = sink,
            log = log,
        )
    }

    fun unbind(conn: ServiceConnection?) {
        if (conn == null) return
        connections.remove(conn)
        forwarder.unbind(conn)
        main.post { runCatching { conn.onServiceDisconnected(ComponentName(GMS_PACKAGE, STUB_COMPONENT)) } }
    }

    companion object {
        const val GMS_PACKAGE = "com.google.android.gms"
        const val PLAY_STORE_PACKAGE = "com.android.vending"
        const val STUB_COMPONENT = "opengbox.integrity.StubService"

        /** 公开 SDK 的服务 action → 校验类型。 */
        val ACTION_TO_API: Map<String, IntegrityApi> = mapOf(
            // 真机实测：Play Core 的 Integrity 客户端真正绑定的是这条（发给 Play 商店）
            "com.google.android.play.core.integrityservice.BIND_INTEGRITY_SERVICE" to IntegrityApi.PLAY_INTEGRITY,
            "com.google.android.play.core.integrityservice.BIND_EXPRESS_INTEGRITY_SERVICE" to IntegrityApi.PLAY_INTEGRITY_EXPRESS,
            // 兼容旧版本/其它 SDK 的写法
            "com.google.android.play.core.integrity.service.START" to IntegrityApi.PLAY_INTEGRITY,
            "com.google.android.play.core.expressintegrityservice.START" to IntegrityApi.PLAY_INTEGRITY_EXPRESS,
            "com.google.android.gms.safetynet.service.START" to IntegrityApi.SAFETYNET,
            "com.google.android.gms.droidguard.service.START" to IntegrityApi.DROIDGUARD,
            "com.google.android.gms.droidguard.service.BIND" to IntegrityApi.DROIDGUARD,
            // GMS 统一入口（SafetyNet/DroidGuard/Auth 实际都绑这里）
            "com.google.android.gms.common.service.START" to IntegrityApi.GMS_BROKER,
        )

        /**
         * 真机实测（Android 12 / GMS 26.29.32）：
         * - Play Integrity / Express 的 `...integrity.service.START` **绑定不到**（GMS 没声明该 action）；
         * - SafetyNet / DroidGuard / Auth / Common **全部绑到同一个 Broker 服务**，
         *   描述符统一是 `com.google.android.gms.common.internal.IGmsServiceBroker`；
         * - 也就是说，真正要拦截的是 `IGmsServiceBroker.getService(...)`，
         *   而不是各业务服务的 AIDL。
         */
        const val BROKER_ACTION = "com.google.android.gms.common.service.START"
        const val BROKER_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker"

        /** Binder 描述符：客户端用 `Stub.asInterface()` 时按描述符匹配。 */
        fun descriptorOf(api: IntegrityApi): String = when (api) {
            IntegrityApi.PLAY_INTEGRITY -> "com.google.android.play.core.integrity.protocol.IIntegrityService"
            IntegrityApi.PLAY_INTEGRITY_EXPRESS -> "com.google.android.play.core.integrity.protocol.IExpressIntegrityService"
            IntegrityApi.SAFETYNET -> "com.google.android.gms.safetynet.internal.ISafetyNetService"
            IntegrityApi.DROIDGUARD -> BROKER_DESCRIPTOR
            IntegrityApi.GMS_BROKER -> BROKER_DESCRIPTOR
            else -> "com.tony.opengbox.integrity.IStubService"
        }
    }
}

/**
 * 本地桩 Binder。
 *
 * - 普通 token 场景：回 Bundle（`token/integrityToken/errorCode/expiresAt`）；
 * - **GBox 式空快照**：`reply.writeByteArray(ByteArray(0))`，让上层拿到"空 verdict"而不是"失败"；
 * - **ONE_WAY 请求**（真机实测：Integrity 的 requestIntegrityToken 就是 code=2 + FLAG_ONEWAY）：
 *   先把 parcel 结构 dump 出来，再按策略通过 callback binder 异步回包。
 */
class IntegrityStubBinder(
    private val api: IntegrityApi,
    private val action: String,
    private val manager: IntegrityManager,
    private val guestPackage: String,
    private val emptySnapshot: Boolean,
    private val sink: TraceSink? = null,
    private val log: (String) -> Unit,
) : Binder() {

    private val emitter = IntegrityCallbackEmitter(log, sink)

    override fun getInterfaceDescriptor(): String = IntegrityBindInterceptor.descriptorOf(api)

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        val bytes = runCatching { data.marshall() }.getOrNull()
        log("integrity[$action] pkg=$guestPackage transaction=$code size=${data.dataSize()}")
        android.util.Log.i(
            "OpenGBoxTrace",
            "stub[$action] code=$code size=${data.dataSize()} oneway=${flags and IBinder.FLAG_ONEWAY != 0}",
        )
        if (bytes != null) {
            val dump = AidlParcel.describe(bytes)
            android.util.Log.i("OpenGBoxTrace", "stub parcel:\n$dump")
            sink?.write("≡ stub $action code=$code size=${bytes.size}\n$dump")
        }

        // 入站方向：把"当前调用方"换成 guest，容器内策略判断看到的是 guest 身份
        val identity = manager.guestIdentityFor(guestPackage)
        return IdentityScope.runAs(identity) {
            handle(code, data, reply, flags, bytes)
        }
    }

    private fun handle(code: Int, data: Parcel, reply: Parcel?, flags: Int, bytes: ByteArray?): Boolean {
        val oneWay = flags and IBinder.FLAG_ONEWAY != 0
        if (oneWay || isRequestTransaction(api, code)) {
            handleAsync(data, bytes)
            return true
        }
        if (reply == null) return true

        if (emptySnapshot || api == IntegrityApi.DROIDGUARD) {
            runCatching {
                reply.writeNoException()
                reply.writeByteArray(ByteArray(0))
                reply.writeInt(0) // status OK
            }
            return true
        }

        val token = when (manager.settings.strategy) {
            IntegrityStrategy.LOCAL_SHIM -> "opengbox-local-shim:${System.currentTimeMillis()}"
            IntegrityStrategy.REMOTE_ATTEST -> "opengbox-remote-pending:${System.currentTimeMillis()}"
            IntegrityStrategy.PASSTHROUGH -> ""
        }

        runCatching {
            reply.writeNoException()
            reply.writeBundle(Bundle().apply {
                putInt("errorCode", 0)
                putString("token", token)
                putString("integrityToken", token)
                putLong("expiresAt", System.currentTimeMillis() + 5 * 60_000)
            })
        }
        return true
    }

    /** ONE_WAY：找 callback binder，按策略异步回包。 */
    private fun handleAsync(data: Parcel, bytes: ByteArray?) {
        if (bytes == null) {
            log("integrity[$action] 无法 marshall，忽略")
            return
        }

        val slot = AidlParcel.binders(bytes).firstOrNull()
        if (slot == null) {
            log("integrity[$action] 未找到 callback binder（size=${bytes.size}）")
            return
        }

        val callback = runCatching {
            data.setDataPosition(slot.offset)
            data.readStrongBinder()
        }.getOrNull()
        if (callback == null) {
            log("integrity[$action] callback binder 读取失败（offset=${slot.offset}）")
            return
        }

        val descriptor = runCatching { callback.interfaceDescriptor }.getOrNull()
        log("integrity[$action] callback desc=$descriptor offset=${slot.offset} kind=${slot.kind}")
        sink?.write("≡ callback desc=$descriptor offset=${slot.offset} ${slot.kind}")

        val nonce = CallbackProtocol.guessNonce(
            AidlParcel.strings16(bytes).map { it.value },
        )
        if (nonce.isNotEmpty()) sink?.write("≡ nonce=$nonce")

        when (manager.settings.strategy) {
            IntegrityStrategy.LOCAL_SHIM -> {
                val token = "opengbox-local-shim:${System.currentTimeMillis()}"
                val attempts = emitter.emit(callback, descriptor, token)
                log("integrity[$action] 本地桩回包 ${attempts.joinToString { "${it.shape.shapeId}#${it.code}:${it.ok}" }}")
            }

            IntegrityStrategy.REMOTE_ATTEST -> {
                log("integrity[$action] 远程代签：nonce=${nonce.take(24)}")
                manager.acquireTokenAsync(guestPackage, nonce, api.name.lowercase()) { result ->
                    if (result.ok && result.token != null) {
                        emitter.emit(callback, descriptor, result.token)
                        log("integrity[$action] 代签 token 已回填")
                    } else {
                        log("integrity[$action] 代签失败：${result.message}")
                        emitter.emit(callback, descriptor, "", errorCode = -8)
                    }
                }
            }

            IntegrityStrategy.PASSTHROUGH -> {
                log("integrity[$action] 空快照/直通：不回包（由上层按空 verdict 处理）")
                if (emptySnapshot) emitter.emit(callback, descriptor, "")
            }
        }
    }

    /** 哪些 code 属于"取 token"的请求（非 ONE_WAY 时也走异步回包）。 */
    private fun isRequestTransaction(api: IntegrityApi, code: Int): Boolean = when (api) {
        IntegrityApi.PLAY_INTEGRITY -> code == 2
        IntegrityApi.PLAY_INTEGRITY_EXPRESS -> code == 1
        else -> false
    }
}
