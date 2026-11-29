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
import android.os.RemoteException
import java.util.Collections

/**
 * 拦截 guest 对完整性服务的 `bindService`（T2.5.3）。
 *
 * 触发点：guest 内的 Play Core SDK 会 `bindService(Intent("com.google.android.play.core.integrity.service.START"))`；
 * 由于 guest 跑在我们的进程里、且它的 base Context 是 [com.tony.opengbox.core.runtime.GuestContext]，
 * 这一调用会先经过这里。
 *
 * 策略：
 * - `PASSTHROUGH`：放行（交给系统 GMS / microG）；
 * - `REMOTE_ATTEST`：返回本地桩 Binder，桩内部再走远程代签（真实协议回填在 M4 与 Binder Hook 对齐后完成）；
 * - `LOCAL_SHIM`：返回本地桩，直接回合成 token。
 */
class IntegrityBindInterceptor(
    private val manager: IntegrityManager,
    private val log: (String) -> Unit,
) {

    private val main = Handler(Looper.getMainLooper())
    private val connections = Collections.synchronizedSet(HashSet<ServiceConnection>())

    /** @return true 表示已被接管（调用方不需要再走系统 bindService）。 */
    fun intercept(intent: Intent?, conn: ServiceConnection?, context: Context): Boolean {
        val action = intent?.action ?: intent?.component?.className ?: return false
        val api = ACTION_TO_API[action] ?: return false

        val strategy = manager.settings.strategy
        log("bindService $action（策略：${strategy.id}）")

        if (strategy == IntegrityStrategy.PASSTHROUGH) return false

        val binder = IntegrityStubBinder(api, action, manager, log)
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
        const val STUB_COMPONENT = "opengbox.integrity.StubService"

        /** 公开 SDK 的服务 action → 校验类型。 */
        val ACTION_TO_API: Map<String, IntegrityApi> = mapOf(
            "com.google.android.play.core.integrity.service.START" to IntegrityApi.PLAY_INTEGRITY,
            "com.google.android.play.core.expressintegrityservice.START" to IntegrityApi.PLAY_INTEGRITY_EXPRESS,
            "com.google.android.gms.safetynet.service.START" to IntegrityApi.SAFETYNET,
        )

        /** Binder 描述符：客户端用 `Stub.asInterface()` 时按描述符匹配。 */
        fun descriptorOf(api: IntegrityApi): String = when (api) {
            IntegrityApi.PLAY_INTEGRITY -> "com.google.android.play.core.integrity.service.IIntegrityService"
            IntegrityApi.PLAY_INTEGRITY_EXPRESS -> "com.google.android.play.core.expressintegrityservice.IExpressIntegrityService"
            IntegrityApi.SAFETYNET -> "com.google.android.gms.safetynet.internal.ISafetyNetService"
            else -> "com.tony.opengbox.integrity.IStubService"
        }
    }
}

/**
 * 本地桩 Binder：对**任何** transaction 都回一个包含 token 的 Bundle，并记录 transaction code，
 * 便于后续按真实 AIDL 精确回填（当前是“尽力而为”的兼容实现）。
 */
class IntegrityStubBinder(
    private val api: IntegrityApi,
    private val action: String,
    private val manager: IntegrityManager,
    private val log: (String) -> Unit,
) : Binder() {

    override fun getInterfaceDescriptor(): String = IntegrityBindInterceptor.descriptorOf(api)

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        log("integrity[$action] transaction=$code strategy=${manager.settings.strategy.id}")

        val token = when (manager.settings.strategy) {
            IntegrityStrategy.LOCAL_SHIM -> "opengbox-local-shim:${System.currentTimeMillis()}"
            IntegrityStrategy.REMOTE_ATTEST -> "opengbox-remote-pending:${System.currentTimeMillis()}"
            IntegrityStrategy.PASSTHROUGH -> ""
        }

        if (reply != null) {
            runCatching {
                reply.writeNoException()
                reply.writeBundle(Bundle().apply {
                    putInt("errorCode", 0)
                    putString("token", token)
                    putString("integrityToken", token)
                    putLong("expiresAt", System.currentTimeMillis() + 5 * 60_000)
                })
            }
        }
        return true
    }
}
