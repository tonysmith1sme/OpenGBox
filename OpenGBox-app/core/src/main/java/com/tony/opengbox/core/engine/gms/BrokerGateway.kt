package com.tony.opengbox.core.engine.gms

import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel

/**
 * GMS 统一服务入口网关（`IGmsServiceBroker`）。
 *
 * 真机实测（docs/16）：SafetyNet / DroidGuard / Auth / Common 的 `bindService` **全部**绑到同一个
 * broker 服务，描述符统一是：
 * ```
 * com.google.android.gms.common.internal.IGmsServiceBroker
 * ```
 * 客户端拿到的不是一个具体业务 AIDL，而是先调
 * ```
 * void getService(IAccount account, int callingUid, int callingPid,
 *                 String serviceName, IGmsServiceCallbacks callbacks)
 * ```
 * 再由 broker 通过 `IGmsServiceCallbacks.onPostInitComplete(int statusCode, IBinder binder, Bundle params)`
 * 把真正的服务 binder 回传。所以只在 action 层面拦截是不够的（GBox 的 `gms/proxy` 包正是
 * 在 broker 层做了代理）。
 *
 * 这个类做两件事：
 * 1. [BrokerRequest]：**确定性**解析 getService 的入参（layout 来自公开的 AIDL 签名）；
 * 2. [GmsBrokerStub]：按 [BrokerTable] 的映射把业务服务换成容器自己的桩 binder。
 */
data class BrokerRequest(
    val accountName: String?,
    val accountType: String?,
    val callingUid: Int,
    val callingPid: Int,
    val serviceName: String,
    /** callback binder 在 parcel 里的字节偏移。 */
    val callbackOffset: Int,
) {
    companion object {
        /**
         * 严格按 `getService` 的 AIDL 布局解析；对不上就返回 null（宁可不动，也不要乱回包）。
         */
        fun parse(bytes: ByteArray): BrokerRequest? =
            runCatching { parseOrThrow(bytes) }.getOrNull()

        private fun parseOrThrow(bytes: ByteArray): BrokerRequest {
            var pos = 0
            // writeInterfaceToken(...)
            val token = AidlParcel.string16At(bytes, pos) ?: error("接口描述符读取失败")
            pos += token.bytes

            // IAccount account（可空 parcelable：int 1 + name + type）
            val hasAccount = AidlParcel.intAt(bytes, pos)
            pos += 4
            var name: String? = null
            var type: String? = null
            if (hasAccount != 0) {
                val n = AidlParcel.string16At(bytes, pos) ?: error("账号名读取失败")
                name = n.value
                pos += n.bytes
                val t = AidlParcel.string16At(bytes, pos) ?: error("账号类型读取失败")
                type = t.value
                pos += t.bytes
            }

            val uid = AidlParcel.intAt(bytes, pos)
            pos += 4
            val pid = AidlParcel.intAt(bytes, pos)
            pos += 4
            val svc = AidlParcel.string16At(bytes, pos) ?: error("服务名读取失败")
            pos += svc.bytes

            // 后面必须紧跟一个 binder 对象
            val slot = AidlParcel.binders(bytes).firstOrNull { it.offset == pos }
                ?: error("callback binder 不在预期位置 @$pos")
            return BrokerRequest(
                accountName = name,
                accountType = type,
                callingUid = uid,
                callingPid = pid,
                serviceName = svc.value,
                callbackOffset = slot.offset,
            )
        }
    }
}

/** 业务服务名 → 容器处理方式。 */
enum class BrokerRoute {
    /** 完整性校验：交给容器桩（策略由 IntegrityManager 决定）。 */
    INTEGRITY,

    /** SafetyNet：容器桩。 */
    SAFETYNET,

    /** DroidGuard：空快照/容器桩（照搬 GBox 对 Play 商店的处理）。 */
    DROIDGUARD,

    /** Google 登录鉴权：身份桥（M4 的 AccountBridge）。 */
    AUTH,

    /** 其它：不接管，交回系统。 */
    NONE,
}

/**
 * 服务名到路由的映射。
 *
 * GMS 内部的服务名是包名式的 action 字符串，这里按**后缀关键字**匹配，
 * 以免把 `...internal.googleauth.IGoogleAuthService` 之类的变体漏掉。
 */
object BrokerTable {

    private val RULES: List<Pair<String, BrokerRoute>> = listOf(
        "integrity" to BrokerRoute.INTEGRITY,
        "safetynet" to BrokerRoute.SAFETYNET,
        "droidguard" to BrokerRoute.DROIDGUARD,
        "auth" to BrokerRoute.AUTH,
    )

    fun resolve(serviceName: String?): BrokerRoute {
        val s = serviceName?.lowercase() ?: return BrokerRoute.NONE
        return RULES.firstOrNull { s.contains(it.first) }?.second ?: BrokerRoute.NONE
    }
}

/**
 * broker 桩：把 `getService` 的应答改写成容器自己的 binder。
 *
 * 未映射的服务名一律回 `statusCode = 8`（`SERVICE_INVALID`），让客户端走它自己的
 * "服务不可用"分支，而不是拿到一个假 binder 之后在业务方法上崩。
 */
class GmsBrokerStub(
    private val log: (String) -> Unit,
    private val stubFor: (BrokerRoute, String) -> IBinder?,
) : Binder() {

    override fun getInterfaceDescriptor(): String = DESCRIPTOR

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != TRANSACTION_GET_SERVICE) {
            log("broker code=$code 未处理")
            return true
        }
        val bytes = runCatching { data.marshall() }.getOrNull()
        val request = bytes?.let { BrokerRequest.parse(it) }
        if (request == null) {
            log("broker getService 解析失败 size=${bytes?.size}")
            return true
        }
        log("broker getService svc=${request.serviceName} uid=${request.callingUid} pid=${request.callingPid}")

        val callback = readBinderAt(data, request.callbackOffset)
        if (callback == null) {
            log("broker getService 找不到 callback binder")
            return true
        }

        val route = BrokerTable.resolve(request.serviceName)
        val stub = stubFor(route, request.serviceName)
        respond(callback, stub)
        return true
    }

    private fun readBinderAt(data: Parcel, offset: Int): IBinder? = runCatching {
        data.setDataPosition(offset)
        data.readStrongBinder()
    }.onFailure { log("broker 读 callback 失败：${it.javaClass.simpleName}") }
        .getOrNull()

    /**
     * `onPostInitComplete(int statusCode, IBinder binder, Bundle params)`。
     * Bundle 为 null 时 AIDL 写 -1。
     */
    private fun respond(callback: IBinder, stub: IBinder?) {
        val status = if (stub == null) STATUS_SERVICE_INVALID else 0
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(CALLBACK_DESCRIPTOR)
            data.writeInt(status)
            data.writeStrongBinder(stub)
            data.writeInt(-1) // params = null
            val ok = callback.transact(TRANSACTION_ON_POST_INIT_COMPLETE, data, reply, 0)
            log("broker reply status=$status binder=${stub != null} ok=$ok")
        } catch (t: Throwable) {
            log("broker reply 失败 ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    companion object {
        const val DESCRIPTOR = "com.google.android.gms.common.internal.IGmsServiceBroker"
        const val CALLBACK_DESCRIPTOR = "com.google.android.gms.common.internal.IGmsCallbacks"

        const val TRANSACTION_GET_SERVICE = 1
        const val TRANSACTION_ON_POST_INIT_COMPLETE = 1

        /** `ConnectionResult.SERVICE_INVALID` */
        const val STATUS_SERVICE_INVALID = 8
    }
}
