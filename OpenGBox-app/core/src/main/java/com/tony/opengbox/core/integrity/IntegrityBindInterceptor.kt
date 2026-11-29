package com.tony.opengbox.core.integrity

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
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
        val api = ACTION_TO_API[action] ?: return false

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
            IntegrityApi.PLAY_INTEGRITY -> "com.google.android.play.core.integrity.service.IIntegrityService"
            IntegrityApi.PLAY_INTEGRITY_EXPRESS -> "com.google.android.play.core.expressintegrityservice.IExpressIntegrityService"
            IntegrityApi.SAFETYNET -> "com.google.android.gms.safetynet.internal.ISafetyNetService"
            IntegrityApi.DROIDGUARD -> "com.google.android.gms.droidguard.internal.IDroidGuardService"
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
        log("integrity[$action] pkg=$guestPackage transaction=$code")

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
}
