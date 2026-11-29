package com.tony.opengbox.core.integrity

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import com.tony.opengbox.core.antidetect.AntiDetectStore
import java.util.Collections

/**
 * 拦截 guest 对完整性服务的 `bindService`（T2.5.3 + 照搬 GBox 的处理方式）。
 *
 * 覆盖两类：
 * 1. **Play Integrity / SafetyNet**：按策略回包（直通 / 远程代签 / 本地桩）；
 * 2. **DroidGuard**：GBox 的处理是——Play 商店的 `play_verdict_registry` / `pia_express` 两条 flow
 *    直接返回**空快照**（`new byte[0]`），其它调用走云机。这里在容器层等价实现：
 *    - 命中 Play 商店 + 打开空快照开关 → 返回 0 字节；
 *    - 其它情况 → 返回本地桩 token（远程代签在 [RemoteAttestClient] 完成后回填）。
 */
class IntegrityBindInterceptor(
    private val manager: IntegrityManager,
    private val antiDetectStore: AntiDetectStore? = null,
    private val log: (String) -> Unit,
) {

    private val main = Handler(Looper.getMainLooper())
    private val connections = Collections.synchronizedSet(HashSet<ServiceConnection>())

    /** @return true 表示已被接管（调用方不需要再走系统 bindService）。 */
    fun intercept(intent: Intent?, conn: ServiceConnection?, context: Context, guestPackage: String): Boolean {
        val action = intent?.action ?: intent?.component?.className ?: return false
        val api = ACTION_TO_API[action] ?: run {
            android.util.Log.i("OpenGBoxTrace", "bind pass-through action=$action pkg=$guestPackage")
            return false
        }
        android.util.Log.i("OpenGBoxTrace", "bind intercepted action=$action pkg=$guestPackage strategy=${manager.settings.strategy.id}")

        val strategy = manager.settings.strategy
        val anti = antiDetectStore?.get(guestPackage)

        val emptySnapshot = api == IntegrityApi.DROIDGUARD &&
            anti?.playIntegrityEmptySnapshot == true &&
            guestPackage == PLAY_STORE_PACKAGE

        log("bindService $action（策略：${strategy.id}${if (emptySnapshot) "，空快照" else ""}）")

        if (strategy == IntegrityStrategy.PASSTHROUGH && !emptySnapshot) return false

        val binder = IntegrityStubBinder(
            api = api,
            action = action,
            manager = manager,
            guestPackage = guestPackage,
            emptySnapshot = emptySnapshot,
            log = log,
        )
        val component = ComponentName(GMS_PACKAGE, STUB_COMPONENT)
        conn?.let {
            connections += it
            main.post { runCatching { it.onServiceConnected(component, binder) } }
        }
        return true
    }

    fun unbind(conn: ServiceConnection?) {
        if (conn == null) return
        connections.remove(conn)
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
        )

        /**
         * 真机实测（Android 12 / GMS 26.29.32）：
         * - Play Integrity / Express 的 `...integrity.service.START` **绑定不到**（GMS 没声明该 action）；
         * - SafetyNet / DroidGuard / Auth / Common **全部绑到同一个 Broker 服务**，
         *   描述符统一是 `com.google.android.gms.common.internal.IGmsServiceBroker`；
         * - 也就是说，真正要拦截的是 `IGmsServiceBroker.getService(...)`（GBox 的 `gms/proxy` 包正是这么做的），
         *   而不是各业务服务的 AIDL。
         */
        const val BROKER_ACTION = "com.google.android.gms.common.service.START"
        const val BROKER_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker"

        /** Binder 描述符：客户端用 `Stub.asInterface()` 时按描述符匹配。 */
        fun descriptorOf(api: IntegrityApi): String = when (api) {
            // 真机实测描述符（Play 商店侧实现）
            IntegrityApi.PLAY_INTEGRITY -> "com.google.android.play.core.integrity.protocol.IIntegrityService"
            IntegrityApi.PLAY_INTEGRITY_EXPRESS -> "com.google.android.play.core.integrity.protocol.IExpressIntegrityService"
            IntegrityApi.SAFETYNET -> "com.google.android.gms.safetynet.internal.ISafetyNetService"
            IntegrityApi.DROIDGUARD -> "com.google.android.gms.common.internal.IGmsServiceBroker"
            else -> "com.tony.opengbox.integrity.IStubService"
        }
    }
}

/**
 * 本地桩 Binder。
 *
 * - 普通 token 场景：回 Bundle（`token/integrityToken/errorCode/expiresAt`）；
 * - **GBox 式空快照**：`reply.writeByteArray(ByteArray(0))`，让上层拿到"空 verdict"而不是"失败"。
 */
class IntegrityStubBinder(
    private val api: IntegrityApi,
    private val action: String,
    private val manager: IntegrityManager,
    private val guestPackage: String,
    private val emptySnapshot: Boolean,
    private val log: (String) -> Unit,
) : Binder() {

    override fun getInterfaceDescriptor(): String = IntegrityBindInterceptor.descriptorOf(api)

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        log("integrity[$action] pkg=$guestPackage transaction=$code size=${data.dataSize()}")
        android.util.Log.i(
            "OpenGBoxTrace",
            "stub[$action] code=$code size=${data.dataSize()} oneway=${flags and IBinder.FLAG_ONEWAY != 0}",
        )
        runCatching {
            val bytes = data.marshall()
            val n = minOf(bytes.size, 192)
            android.util.Log.i(
                "OpenGBoxTrace",
                "stub hex($n/${bytes.size})=" + bytes.copyOfRange(0, n).joinToString("") { "%02x".format(it) },
            )
        }.onFailure {
            android.util.Log.i("OpenGBoxTrace", "stub hex unavailable: ${it.javaClass.simpleName}")
        }

        // ONE_WAY 请求（真机实测：Integrity 的 requestIntegrityToken 就是 code=2 + FLAG_ONEWAY）
        if (flags and IBinder.FLAG_ONEWAY != 0) {
            // 尽力找出回调 Binder（协议未知，用位置扫描 + try/catch，只用于抓协议）
            val callback = scanBinder(data)
            android.util.Log.i(
                "OpenGBoxTrace",
                "stub callback=${callback != null} desc=${callback?.let { runCatching { it.interfaceDescriptor }.getOrNull() }}",
            )
            if (callback != null) {
                val desc = runCatching { callback.interfaceDescriptor }.getOrNull()
                log("integrity callback binder: desc=$desc")
                if (manager.settings.strategy == IntegrityStrategy.LOCAL_SHIM) {
                    invokeCallback(callback, "opengbox-local-shim:${System.currentTimeMillis()}")
                }
            } else {
                log("integrity callback binder: 未找到（parcel size=${data.dataSize()}）")
            }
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

    /** 在未知布局的 parcel 里按 4 字节步进找第一个 Binder（仅用于抓协议/调试）。 */
    private fun scanBinder(data: Parcel): IBinder? {
        val limit = minOf(data.dataSize(), 512)
        for (pos in 0 until limit step 4) {
            val b = runCatching {
                data.setDataPosition(pos)
                data.readStrongBinder()
            }.getOrNull()
            if (b != null) return b
        }
        runCatching { data.setDataPosition(0) }
        return null
    }

    /**
     * 尝试用 Bundle 回包（code 1/2 都试），用于观察 Play Core 的回调协议。
     * 失败只记录，不影响主流程。
     */
    private fun invokeCallback(callback: IBinder, token: String) {
        listOf(1, 2).forEach { code ->
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            runCatching {
                data.writeInterfaceToken(getInterfaceDescriptor())
                data.writeBundle(Bundle().apply {
                    putInt("errorCode", 0)
                    putString("token", token)
                    putString("integrityToken", token)
                })
                val ok = callback.transact(code, data, reply, 0)
                log("integrity callback code=$code ok=$ok replySize=${reply.dataSize()}")
            }.onFailure {
                log("integrity callback code=$code 失败：${it.javaClass.simpleName}: ${it.message}")
            }
            data.recycle()
            reply.recycle()
        }
    }
}
