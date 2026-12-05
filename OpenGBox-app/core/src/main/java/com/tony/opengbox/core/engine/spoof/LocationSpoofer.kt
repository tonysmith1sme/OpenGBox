package com.tony.opengbox.core.engine.spoof

import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * 容器内的**位置伪造**。
 *
 * 真机/模拟器现状：模拟器上定位链路常常整条不通（没有 GMS 的 fused provider、
 * GPS provider 没数据），应用拿到的永远是 null —— 地图、签到、打车、天气这类应用
 * 在容器里直接用不了。
 *
 * 做法见 [ServiceBinderSpoofer]：把 `location` 服务的 Binder 换成"本地接口 → 动态代理"，
 * 于是 guest 调 `LocationManager` 的那些方法会落到按**方法名**分发的伪造实现上：
 * ```
 * getLastLocation / getLastKnownLocation   → 假坐标
 * requestLocationUpdates / getCurrentLocation → 异步把假坐标推给 listener
 * isProviderEnabled / isLocationEnabled     → true
 * getAllProviders / getProviders            → gps + network
 * 其它                                       → 原样转发真实服务
 * ```
 *
 * 为什么不是子类：`LocationManager` 在 SDK 里没有公开构造函数（`javap android.jar` 只有
 * 类声明），继承编不过；而它的服务字段是非 SDK 成员，Android 9+ 的 hidden API 会把它
 * 从反射枚举里过滤掉（真机实测 API 35 只剩静态常量）。
 */
class LocationSpoofer(
    private val hostContext: Context,
    /** 每次读配置（guest 切换时能被 SpoofRuntime.activate 改掉）。 */
    private val config: () -> SpoofConfig,
    private val log: (String) -> Unit,
) {

    @Volatile
    private var instance: LocationManager? = null

    @Volatile
    private var failure: String? = null

    fun status(): String = when {
        instance != null -> "位置伪造：已接管（${config().latitude}, ${config().longitude}）"
        failure != null -> "位置伪造：不可用（$failure）"
        else -> "位置伪造：未初始化"
    }

    @Synchronized
    fun manager(): LocationManager? {
        instance?.let { return it }
        if (failure != null) return null

        val result = ServiceBinderSpoofer.install(
            serviceName = "location",
            interfaceName = "android.location.ILocationManager",
            label = "location",
            log = log,
            fabricate = ::fabricate,
        )
        if (!result.installed) {
            failure = "location 服务替换失败：${result.note}"
            log(failure!!)
            return null
        }

        val real = runCatching {
            hostContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        }.getOrNull() ?: run {
            failure = "宿主没有 LocationManager（location 服务不存在）"
            log(failure!!)
            return null
        }
        instance = real
        log(status())
        return real
    }

    /** 假位置对象（time/elapsedRealtime 都要填，否则部分版本会认为是过期位置）。 */
    fun fakeLocation(provider: String = LocationManager.GPS_PROVIDER): Location = Location(provider).apply {
        val cfg = config()
        latitude = cfg.latitude
        longitude = cfg.longitude
        accuracy = cfg.accuracyMeters
        altitude = 50.0
        speed = 0f
        bearing = 0f
        time = System.currentTimeMillis()
        @Suppress("DEPRECATION")
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }

    private fun fabricate(
        method: String,
        args: Array<Any?>?,
        returnType: Class<*>?,
        forward: () -> Any?,
    ): ServiceBinderSpoofer.Fabricated? = when {
        method.startsWith("getLastLocation") || method.startsWith("getLastKnownLocation") ->
            ServiceBinderSpoofer.fabricated(fakeLocation(providerOf(args)))

        method.startsWith("getCurrentLocation") || method.startsWith("requestLocationUpdates") -> {
            pushToListeners(args)
            ServiceBinderSpoofer.fabricated(null)
        }

        method.startsWith("isProviderEnabled") || method.startsWith("hasProvider") ||
            method.startsWith("isLocationEnabled") || method.startsWith("isLocationServiceEnabled") ||
            method.startsWith("isAutomotiveGnssSuspended") ->
            ServiceBinderSpoofer.fabricated(true)

        method.startsWith("getAllProviders") || method.startsWith("getProviders") ->
            ServiceBinderSpoofer.fabricated(listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER))

        method.startsWith("registerGnssStatusCallback") ||
            method.startsWith("unregisterGnssStatusCallback") ||
            method.startsWith("addGnssMeasurementsListener") ||
            method.startsWith("removeGnssMeasurementsListener") ||
            method.startsWith("addGnssNavigationMessageListener") ||
            method.startsWith("removeGnssNavigationMessageListener") ||
            method.startsWith("addListener") || method.startsWith("removeListener") ||
            method.startsWith("requestGeofence") || method.startsWith("removeGeofence") ->
            ServiceBinderSpoofer.fabricated(null)

        else -> null
    }

    private fun providerOf(args: Array<Any?>?): String =
        args?.filterIsInstance<String>()?.firstOrNull { it.isNotBlank() } ?: LocationManager.GPS_PROVIDER

    /** 把假坐标推给本次请求里出现的 `ILocationListener`（异步，模拟真实回调时机）。 */
    private fun pushToListeners(args: Array<Any?>?) {
        val listener = args?.firstOrNull { it != null && isLocationListener(it) } ?: return
        val location = fakeLocation(providerOf(args))
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val method = listener.javaClass.methods.firstOrNull {
                    it.name == "onLocationChanged" && it.parameterTypes.size == 1
                }
                method?.isAccessible = true
                method?.invoke(listener, location)
            }.onFailure { log("位置回调失败：${it.javaClass.simpleName}") }
        }
    }

    private fun isLocationListener(value: Any): Boolean =
        value.javaClass.interfaces.any { it.name.endsWith("ILocationListener") } ||
            value.javaClass.name.contains("ILocationListener")
}
