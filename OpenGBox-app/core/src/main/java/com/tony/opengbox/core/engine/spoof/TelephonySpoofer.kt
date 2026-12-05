package com.tony.opengbox.core.engine.spoof

import android.content.Context
import android.telephony.TelephonyManager

/**
 * 容器内的**运营商 / 设备标识伪造**。
 *
 * 现状问题：模拟器与无 SIM 设备上 telephony 几乎全是空值（`getDeviceId()=null`、
 * `getSubscriberId()=null`、`getSimState()=ABSENT`、`getNetworkOperator()=""`），
 * 多数应用的设备指纹/风控会直接把它判成"异常环境"。
 *
 * 做法与 [LocationSpoofer] 一致（见 [ServiceBinderSpoofer]）：把 `phone` / `iphonesubinfo`
 * 两个 Binder 换成"本地接口 → 动态代理"，按**方法名**应答，其余转发真实服务。
 *
 * 已知边界：
 * - `getPhoneCount()` / `getActiveModemCount()` 这类**管理器本地字段**读出来的值不经过
 *   AIDL，改不掉（模拟器上是 1，通常可接受）；
 * - 真实网络返回的东西（信号强度、小区列表）只给空值/无。
 */
class TelephonySpoofer(
    private val hostContext: Context,
    private val config: () -> SpoofConfig,
    private val packageName: () -> String,
    private val log: (String) -> Unit,
) {

    @Volatile
    private var instance: TelephonyManager? = null

    @Volatile
    private var failure: String? = null

    private val operator: OperatorInfo get() = config().operator

    // 不缓存：guest 实例切换后（多开/换包名）标识要跟着变
    private val imeiValue: String get() = SpoofIdentity.imei(packageName())
    private val meidValue: String get() = SpoofIdentity.meid(packageName())
    private val imsiValue: String get() = SpoofIdentity.imsi(packageName(), operator)
    private val iccidValue: String get() = SpoofIdentity.iccid(packageName())
    private val msisdnValue: String get() = SpoofIdentity.msisdn(packageName())

    fun status(): String = when {
        instance != null ->
            "运营商伪造：已接管（${operator.operatorName} ${operator.numeric}，" +
                "imei=$imeiValue imsi=$imsiValue）"
        failure != null -> "运营商伪造：不可用（$failure）"
        else -> "运营商伪造：未初始化"
    }

    @Synchronized
    fun manager(): TelephonyManager? {
        instance?.let { return it }
        if (failure != null) return null

        // `phone` = ITelephony（设备号/状态），`iphonesubinfo` = IPhoneSubInfo（IMSI/本机号/ICCID）
        val phone = ServiceBinderSpoofer.install(
            serviceName = "phone",
            interfaceName = "com.android.internal.telephony.ITelephony",
            label = "telephony",
            log = log,
            fabricate = ::fabricate,
        )
        val subInfo = ServiceBinderSpoofer.install(
            serviceName = "iphonesubinfo",
            interfaceName = "com.android.internal.telephony.IPhoneSubInfo",
            label = "telephony.subinfo",
            log = log,
            fabricate = ::fabricate,
        )
        if (!phone.installed && !subInfo.installed) {
            failure = "phone/iphonesubinfo 均替换失败（${phone.note}；${subInfo.note}）"
            log(failure!!)
            return null
        }

        val real = runCatching {
            hostContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        }.getOrNull() ?: run {
            failure = "宿主没有 TelephonyManager（无 telephony 服务）"
            log(failure!!)
            return null
        }
        instance = real
        log(status())
        return real
    }

    private fun fabricate(
        method: String,
        args: Array<Any?>?,
        returnType: Class<*>?,
        forward: () -> Any?,
    ): ServiceBinderSpoofer.Fabricated? {
        for ((match, value) in rules) {
            if (match(method)) return ServiceBinderSpoofer.fabricated(value())
        }
        return null
    }

    /** 规则顺序敏感：越具体的名字放越前面（`...OperatorName` 必须先于 `...Operator`）。 */
    private val rules: List<Pair<(String) -> Boolean, () -> Any?>> = listOf(
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.contains("OperatorName") },
            { operator.operatorName as Any? },
        ),
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.startsWith("getSimOperator") || m.startsWith("getNetworkOperator") },
            { operator.numeric as Any? },
        ),
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.contains("CountryIso") },
            { operator.countryIso as Any? },
        ),
        Pair<(String) -> Boolean, () -> Any?>({ m: String -> m.contains("SimState") }, { SIM_STATE_READY }),
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.startsWith("getSubscriberId") },
            { imsiValue as Any? },
        ),
        Pair<(String) -> Boolean, () -> Any?>({ m: String -> m.contains("Meid") }, { meidValue as Any? }),
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.startsWith("getDeviceId") || m.contains("Imei") },
            { imeiValue as Any? },
        ),
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.startsWith("getLine1Number") },
            { msisdnValue as Any? },
        ),
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.startsWith("getSimSerialNumber") || m.contains("IccId") },
            { iccidValue as Any? },
        ),
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.startsWith("isNetworkRoaming") },
            { false as Any? },
        ),
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.contains("OtaServiceProvisioning") },
            { false as Any? },
        ),
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.startsWith("getDataEnabled") },
            { true as Any? },
        ),
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.contains("ActiveModemCount") || m.contains("PhoneCount") },
            { 1 as Any? },
        ),
        Pair<(String) -> Boolean, () -> Any?>({ m: String -> m.contains("CallState") }, { 0 as Any? }),
        Pair<(String) -> Boolean, () -> Any?>({ m: String -> m.contains("DataState") }, { DATA_STATE_CONNECTED }),
        Pair<(String) -> Boolean, () -> Any?>({ m: String -> m.contains("NetworkType") }, { NETWORK_TYPE_LTE }),
        Pair<(String) -> Boolean, () -> Any?>(
            { m: String -> m.startsWith("getAllCellInfo") || m.startsWith("getNeighboringCellInfo") },
            { emptyList<Any>() as Any? },
        ),
    )

    private companion object {
        const val SIM_STATE_READY = 5
        const val DATA_STATE_CONNECTED = 2
        const val NETWORK_TYPE_LTE = 13
    }
}
