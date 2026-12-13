package com.tony.opengbox.core.engine.spoof

import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import com.tony.opengbox.core.engine.reflect.HiddenApi
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * 系统服务 Binder 的"**本地接口**"替换（位置 / 运营商伪造的挂点）。
 *
 * 为什么不用"改管理器字段"那条路：`LocationManager.mService`、`TelephonyManager` 的
 * 服务字段都是 **非 SDK 成员**，Android 9+ 的 hidden API 策略会把它们从
 * `getDeclaredFields()` 的结果里**过滤掉** —— 真机实测（API 35）枚举出来的只有静态常量，
 * 连 `mContext` 都看不到，`getDeclaredField("mService")` 同样落空。
 *
 * 换一条已被本项目验证过的路（`NotificationBridge` / `JobSchedulerBridge` 用的就是它）：
 * 把 `ServiceManager.sCache[name]` 换成自己的 `Binder`。区别在于——**这次不解析 transaction code**：
 *
 * ```
 * Stub.asInterface(binder)
 *   → binder.queryLocalInterface(DESCRIPTOR)   ← 这里直接返回一个 ILocationManager 动态代理
 *   → 客户端此后调用的是 Java 方法（有方法名！）
 * ```
 *
 * 于是可以按**方法名**伪造（`getLastLocation` / `getDeviceId` / `getSimOperator`…），
 * 不做任何 parcel 编解码；没覆盖到的方法原样转发给真实服务，不会把服务改坏。
 */
object ServiceBinderSpoofer {

    /** 已被我们接管的服务名（观察层据此跳过，否则会把代理覆盖成纯转发）。 */
    private val installedServices = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** 该服务是否已经装了语义化代理。 */
    fun isInstalled(serviceName: String): Boolean = serviceName in installedServices


    /** 伪造出的返回值（明确"已应答"，与"没处理 → 转发"区分）。 */
    class Fabricated(val value: Any?)

    fun fabricated(value: Any?): Fabricated = Fabricated(value)

    data class Result(val installed: Boolean, val note: String)

    /**
     * 把 [serviceName] 的 binder 换成"本地接口 → 动态代理"的版本。
     *
     * @param interfaceName AIDL 接口全名（如 `android.location.ILocationManager`）
     * @param fabricate (方法名, 参数, 返回类型, 转发函数) → 伪造值；
     *        **返回类型必须按接口声明给**（例如 wifi 的列表方法返回 `ParceledListSlice`
     *        而不是 `List`，给错会 ClassCastException）。返回 null 表示转发真实服务。
     *        第 4 个参数 `forward` 让"先取真实值再改写"成为可能（见 connectivity 的
     *        "保留连接状态、去掉 extraInfo" 用法）
     */
    fun install(
        serviceName: String,
        interfaceName: String,
        label: String,
        log: (String) -> Unit,
        propagateFailures: Boolean = false,
        fabricate: (
            method: String,
            args: Array<Any?>?,
            returnType: Class<*>?,
            forward: () -> Any?,
        ) -> Fabricated?,
    ): Result {
        val iface = HiddenApi.forName(interfaceName)
            ?: return Result(false, "接口不存在：$interfaceName")
        val stub = HiddenApi.forName("$interfaceName\$Stub")
            ?: return Result(false, "\$Stub 不存在：$interfaceName")

        val serviceManager = HiddenApi.forName("android.os.ServiceManager")
            ?: return Result(false, "找不到 ServiceManager")
        @Suppress("UNCHECKED_CAST")
        val cache = HiddenApi.getStaticObject(serviceManager, "sCache") as? MutableMap<String, Any>
            ?: return Result(false, "sCache 不可用")

        val realBinder = runCatching {
            HiddenApi.method(serviceManager, "getService", String::class.java)?.invoke(null, serviceName) as? IBinder
        }.getOrNull()

        val realInterface: Any? = realBinder?.let { binder ->
            runCatching {
                stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            }.getOrNull()
        }

        val descriptor = runCatching {
            HiddenApi.getStaticObject(stub, "DESCRIPTOR") as? String
        }.getOrNull() ?: interfaceName

        installedServices.add(serviceName)

        val handler = InvocationHandler { proxy, method, args ->
            when (method.name) {
                // 不能调 proxy.asBinder()：会重新进本 handler，直接 StackOverflowError（实测踩到）
                "asBinder" -> return@InvocationHandler realBinder
                "toString" -> return@InvocationHandler "$label(spoof)"
                "hashCode" -> return@InvocationHandler System.identityHashCode(proxy)
                "equals" -> return@InvocationHandler proxy === args?.getOrNull(0)
            }
            if (propagateFailures) {
                val forwardStrict = {
                    checkNotNull(realInterface) { "System service unavailable: $serviceName" }
                    try {
                        method.isAccessible = true
                        method.invoke(realInterface, *(args ?: emptyArray()))
                    } catch (failure: java.lang.reflect.InvocationTargetException) {
                        throw failure.targetException
                    }
                }
                val hit = fabricate(method.name, args, method.returnType, forwardStrict)
                return@InvocationHandler if (hit != null) hit.value else forwardStrict()
            }
            val hit = runCatching {
                fabricate(method.name, args, method.returnType) { forward(realInterface, method, args) }
            }
                .onFailure { log("$label.${method.name} 伪造异常：${it.javaClass.simpleName}") }
                .getOrNull()
            if (hit != null) return@InvocationHandler coerce(hit.value, method.returnType)
            forward(realInterface, method, args)
        }

        val proxy = runCatching {
            Proxy.newProxyInstance(
                iface.classLoader,
                arrayOf(iface, IInterface::class.java),
                handler,
            ) as IInterface
        }.getOrElse {
            return Result(false, "代理创建失败：${it.javaClass.simpleName}: ${it.message}")
        }

        // 需要一个"自己的 asBinder()"：`IInterface.asBinder` 直接返回该 Binder
        val wrapper = LocalInterfaceBinder(descriptor, realBinder, proxy)
        cache[serviceName] = wrapper
        log("$label 已接管：$serviceName（${interfaceName}）")
        return Result(true, "ok")
    }

    /**
     * 一个"伪装成本地 AIDL 实现"的 Binder。
     *
     * - `queryLocalInterface` 返回动态代理 → 客户端走进程内直调（有方法名可用）；
     * - `onTransact` 原样转发 → 万一客户端仍走 parcel（例如别的进程），行为不变。
     */
    private class LocalInterfaceBinder(
        private val descriptor: String,
        private val realBinder: IBinder?,
        private val local: IInterface,
    ) : Binder() {

        override fun getInterfaceDescriptor(): String = descriptor

        override fun queryLocalInterface(descriptor: String): IInterface? =
            if (descriptor == this.descriptor) local else realBinder?.queryLocalInterface(descriptor)

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean =
            runCatching { realBinder?.transact(code, data, reply, flags) == true }.getOrDefault(false)
    }

    /**
     * 把伪造出来的值转成方法**声明的返回类型**。
     *
     * 动态代理的返回值会被客户端的 `$ProxyN` 直接强转，类型对不上就是
     * `ClassCastException: Couldn't convert result of type java.lang.Object[] to android.net.Network[]`
     * —— Play Store 的 Cronet 初始化死在这上面（进程直接被杀，表现为首页永远转圈）。
     *
     * 数组按声明的组件类型重建（元素类型不符的跳过）；其它类型不匹配时退回该类型的默认值，
     * 绝不把错类型塞回调用方。
     */
    private fun coerce(value: Any?, type: Class<*>): Any? {
        if (value == null) return null
        if (!type.isArray) {
            return if (type.isInstance(value)) value else defaultValue(type)
        }
        val component = type.componentType ?: return defaultValue(type)
        val items: List<Any?> = when (value) {
            is Array<*> -> value.toList()
            is Collection<*> -> value.toList()
            else -> return defaultValue(type)
        }
        val out = java.lang.reflect.Array.newInstance(component, items.size)
        items.forEachIndexed { index, item ->
            if (item != null && component.isInstance(item)) {
                java.lang.reflect.Array.set(out, index, item)
            }
        }
        return out
    }

    private fun forward(realInterface: Any?, method: Method, args: Array<Any?>?): Any? {
        if (realInterface == null) return defaultValue(method.returnType)
        return runCatching {
            method.isAccessible = true
            method.invoke(realInterface, *(args ?: emptyArray()))
        }.getOrElse { defaultValue(method.returnType) }
    }

    /** 转发失败/无真实服务时按返回类型给默认值，避免把异常抛进 guest 调用栈。 */
    private fun defaultValue(type: Class<*>): Any? = when (type) {
        Void.TYPE -> null
        java.lang.Boolean.TYPE -> false
        Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        else -> null
    }

    /** 列出类的字段（`类名.字段:类型`），失败诊断用；hidden API 会过滤掉非 SDK 成员。 */
    fun describe(target: Any, limit: Int = 16): String {
        val out = ArrayList<String>()
        var type: Class<*>? = target.javaClass
        while (type != null && type != Any::class.java && out.size < limit) {
            for (field in type.declaredFields) {
                if (out.size >= limit) break
                out += "${type.simpleName}.${field.name}:${field.type.simpleName}"
            }
            type = type.superclass
        }
        return out.joinToString(", ")
    }
}
