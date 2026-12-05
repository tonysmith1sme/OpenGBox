package com.tony.opengbox.core.engine.reflect

import java.lang.reflect.Field
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * hidden API 访问层。
 *
 * 容器要在**自己的进程里**接管框架服务（`IActivityTaskManager` / `IPackageManager` 的缓存实例），
 * 必然要碰 `@hide` 的类与字段。Android 9 起对反射访问做分级拦截，而 `Field.set` / `Method.invoke`
 * 都会被拦。这里的手段：
 *
 * 1. 先尝试 `VMRuntime.setHiddenApiExemptions`（老版本/部分 ROM 仍然有效）；
 * 2. 字段读写一律走 `sun.misc.Unsafe`（`Unsafe` 本身在公开 API 里，
 *    且 `putObject(base, offset, v)` 不经过反射访问检查，因此不受 hidden API 策略影响）；
 * 3. `Method.invoke` 被拦时把异常如实抛出，由调用方降级——**不静默假装成功**。
 */
object HiddenApi {

    data class Status(
        val unsafeReady: Boolean,
        val exemptionsApplied: Boolean,
        val note: String,
    ) {
        val usable: Boolean get() = unsafeReady
    }

    private val unsafeClass: Class<*>? = runCatching { Class.forName("sun.misc.Unsafe") }.getOrNull()
    private val unsafe: Any? = runCatching {
        val f = unsafeClass!!.getDeclaredField("theUnsafe")
        f.isAccessible = true
        f.get(null)
    }.getOrNull()

    private val staticFieldBase: Method? = runCatching {
        unsafeClass!!.getMethod("staticFieldBase", Field::class.java)
    }.getOrNull()

    private val staticFieldOffset: Method? = runCatching {
        unsafeClass!!.getMethod("staticFieldOffset", Field::class.java)
    }.getOrNull()

    private val objectFieldOffset: Method? = runCatching {
        unsafeClass!!.getMethod("objectFieldOffset", Field::class.java)
    }.getOrNull()

    private val putObject: Method? = runCatching {
        unsafeClass!!.getMethod(
            "putObject",
            Any::class.java,
            java.lang.Long.TYPE,
            Any::class.java,
        )
    }.getOrNull()

    private val getObject: Method? = runCatching {
        unsafeClass!!.getMethod("getObject", Any::class.java, java.lang.Long.TYPE)
    }.getOrNull()

    private val unsafeJava: Method? = runCatching {
        unsafeClass!!.getMethod("getInt", Any::class.java, java.lang.Long.TYPE)
    }.getOrNull()

    /** 只执行一次，结果缓存。 */
    val status: Status by lazy { install() }

    private fun install(): Status {
        val unsafeOk = unsafe != null && staticFieldBase != null && staticFieldOffset != null
        if (!unsafeOk) {
            // 真机事实：部分设备拿不到 sun.misc.Unsafe，但普通字段反射仍然可用
            // （观察层就是这么写进 ServiceManager.sCache 的）。因此这里用探针确认可用性，
            // 而不是把 Unsafe 当成硬前提。
            val reflectionOk = runCatching {
                val probe = Class.forName("android.os.Build").getDeclaredField("MODEL")
                probe.isAccessible = true
                probe.get(null) != null
            }.getOrDefault(false)
            if (!reflectionOk) {
                return Status(false, false, "Unsafe 与字段反射都不可用")
            }
            return Status(
                unsafeReady = true,
                exemptionsApplied = false,
                note = "Unsafe 不可用，改用普通字段反射（targetSdk 28 下可用）",
            )
        }
        val exemptions = runCatching { setHiddenApiExemptions() }.getOrDefault(false)
        return Status(
            unsafeReady = true,
            exemptionsApplied = exemptions,
            note = if (exemptions) "hidden API 已豁免" else "hidden API 豁免失败（改用 Unsafe 直读字段）",
        )
    }

    /**
     * `VMRuntime.setHiddenApiExemptions(new String[]{"Landroid/", "Lcom/android/"})`
     * 多层兜底：先拿 runtime 实例（Unsafe 读静态字段），再反射调用。
     */
    private fun setHiddenApiExemptions(): Boolean {
        val runtimeClass = Class.forName("dalvik.system.VMRuntime")
        val runtime = getStaticObject(runtimeClass, "theRuntime")
            ?: runtimeClass.getDeclaredMethod("getRuntime").apply { isAccessible = true }.invoke(null)
            ?: return false
        val method = runtimeClass.getDeclaredMethod("setHiddenApiExemptions", Array<String>::class.java)
        method.isAccessible = true
        method.invoke(runtime, arrayOf("Landroid/", "Lcom/android/", "Ldalvik/"))
        return true
    }

    fun getStaticObject(clazz: Class<*>, name: String): Any? {
        val field = runCatching { clazz.getDeclaredField(name) }.getOrNull() ?: return null
        // 1) Unsafe 快路径（设备支持时最快）
        val viaUnsafe = runCatching {
            val base = staticFieldBase!!.invoke(unsafe, field)
            val offset = staticFieldOffset!!.invoke(unsafe, field) as Long
            getObject!!.invoke(unsafe, base, offset)
        }.getOrNull()
        if (viaUnsafe != null) return viaUnsafe
        // 2) 纯反射降级：部分设备/ROM 拿不到 sun.misc.Unsafe，但字段反射仍然可用
        return runCatching {
            field.isAccessible = true
            field.get(null)
        }.getOrNull()
    }

    fun setStaticObject(clazz: Class<*>, name: String, value: Any?): Boolean {
        val field = runCatching { clazz.getDeclaredField(name) }.getOrNull() ?: return false
        val viaUnsafe = runCatching {
            val base = staticFieldBase!!.invoke(unsafe, field)
            val offset = staticFieldOffset!!.invoke(unsafe, field) as Long
            putObject!!.invoke(unsafe, base, offset, value)
            true
        }.getOrDefault(false)
        if (viaUnsafe) return true
        return runCatching {
            field.isAccessible = true
            field.set(null, value)
            true
        }.getOrDefault(false)
    }

    fun getInstanceObject(target: Any, name: String): Any? {
        // 必须沿整条继承链找：View.mAttachInfo 定义在 View，而实例是 DecorView
        val field = fieldUpward(target.javaClass, name) ?: return null
        val viaUnsafe = runCatching {
            val offset = objectFieldOffset!!.invoke(unsafe, field) as Long
            getObject!!.invoke(unsafe, target, offset)
        }.getOrNull()
        if (viaUnsafe != null) return viaUnsafe
        return runCatching {
            field.isAccessible = true
            field.get(target)
        }.getOrNull()
    }


    fun setInstanceObject(target: Any, name: String, value: Any?): Boolean {
        val field = fieldUpward(target.javaClass, name) ?: return false
        val viaUnsafe = runCatching {
            val offset = objectFieldOffset!!.invoke(unsafe, field) as Long
            putObject!!.invoke(unsafe, target, offset, value)
            true
        }.getOrDefault(false)
        if (viaUnsafe) return true
        return runCatching {
            field.isAccessible = true
            field.set(target, value)
            true
        }.getOrDefault(false)
    }

    /** 取一个隐藏方法（只取 `Method`，真正 invoke 时如果被拦会抛，由上层降级）。 */
    fun method(clazz: Class<*>, name: String, vararg params: Class<*>): Method? =
        runCatching { clazz.getDeclaredMethod(name, *params).apply { isAccessible = true } }.getOrNull()

    fun forName(name: String): Class<*>? = runCatching { Class.forName(name) }.getOrNull()

    /** 沿继承链向上查找字段（含私有）。View.mAttachInfo 在 View 上，实例却是 DecorView。 */
    private fun fieldUpward(start: Class<*>, name: String): java.lang.reflect.Field? {
        var c: Class<*>? = start
        while (c != null) {
            val cur = c
            val found = runCatching { cur!!.getDeclaredField(name) }.getOrNull()
            if (found != null) return found
            c = cur.superclass
        }
        return null
    }


    /** 沿继承链读取 public static final int（TRANSACTION_* 可能声明在父类）。 */

    /** 读一个静态 int（AIDL 的 TRANSACTION_* 常量都是 public static final int）。 */
    fun getStaticInt(clazz: Class<*>, name: String): Int? {
        val field = fieldUpward(clazz, name) ?: return null
        if (field.type != java.lang.Integer.TYPE) return null
        val viaUnsafe = runCatching {
            val reader = unsafeJava ?: error("no unsafe")
            val base = staticFieldBase!!.invoke(unsafe, field)
            val offset = staticFieldOffset!!.invoke(unsafe, field) as Long
            reader.invoke(unsafe, base, offset) as Int
        }.getOrNull()
        if (viaUnsafe != null) return viaUnsafe
        return runCatching {
            field.isAccessible = true
            field.getInt(null)
        }.getOrNull()
    }

    fun getStaticIntUpward(clazz: Class<*>, name: String): Int? = fieldUpward(clazz, name)?.let { f ->
        runCatching {
            f.isAccessible = true
            f.getInt(null)
        }.getOrNull()
    }

}

/**
 * 框架服务动态代理：把 `IActivityTaskManager` 这类隐藏接口的调用拦下来，
 * 命中 [intercept] 就自己处理，否则原样转发给真实对象。
 */
class FrameworkProxy(
    private val real: Any,
    private val label: String,
    private val log: (String) -> Unit,
    private val intercept: (Method, Array<Any?>) -> Any?,
) : InvocationHandler {

    override fun invoke(proxy: Any, method: Method, args: Array<Any?>?): Any? {
        val argv = args ?: emptyArray()
        when (method.name) {
            "toString" -> return "$label(proxy)"
            "hashCode" -> return System.identityHashCode(proxy)
            "equals" -> return proxy === argv.getOrNull(0)
        }
        runCatching { intercept(method, argv) }
            .onSuccess { r ->
                // HANDLED：明确"已处理且不转发"。void 方法没法用非 null 值表达
                //（代理会把任何非 null 当作返回值），所以用哨兵 + 按返回类型给默认值。
                if (r === HANDLED) return defaultValueOf(method.returnType)
                // THROW：让异常真的抛出到**调用方**。
                // 不能直接 throw 在 intercept 里 —— 那会被上面的 runCatching 吞掉
                // 然后照常 forward（实测：本来想强制 gRPC 失败，结果转发给真实 AMS
                // 返回 false，得到的是 "bindService(...) returned false"，
                // 那是另一条错误路径，客户端不会回退）。
                if (r === THROW) {
                    throw IllegalStateException(
                        "$label.${method.name} 由拦截器强制失败",
                    )
                }
                if (r != null) return coerce(r, method.returnType)
            }
            .onFailure { log("$label.${method.name} 拦截异常：${it.javaClass.simpleName}: ${it.message}") }
        return forward(method, argv)
    }

    /**
     * 把拦截器给的返回值**转成方法声明的返回类型**。
     *
     * 为什么必须有这一步：`IActivityManager.bindServiceInstance(...)` 声明返回 `int`
     * （0 = 成功、负数 = 错误码），拦截器习惯性回 `true`。不转换的话，真假值会一路
     * 送到调用方的 `ContextImpl.bindServiceCommon`，gRPC 的 binder 通道拿到
     * Boolean 直接抛 `RuntimeException from bindService`——
     * 表现就是 Play Store 的 `BackgroundProcessEndpointService` 明明 bind 成功、
     * 连接回调也到了，gRPC 却报 INTERNAL 失败，首页永远拿不到数据。
     */
    private fun coerce(value: Any, type: Class<*>): Any? = when (type) {
        Void.TYPE -> null
        java.lang.Boolean.TYPE -> when (value) {
            is Boolean -> value
            is Number -> value.toInt() != 0
            else -> true
        }
        Integer.TYPE -> when (value) {
            is Number -> value.toInt()
            is Boolean -> if (value) 1 else 0
            else -> 1
        }
        java.lang.Long.TYPE -> when (value) {
            is Number -> value.toLong()
            is Boolean -> if (value) 1L else 0L
            else -> 1L
        }
        java.lang.Short.TYPE -> (value as? Number)?.toShort() ?: 1.toShort()
        java.lang.Byte.TYPE -> (value as? Number)?.toByte() ?: 1.toByte()
        java.lang.Float.TYPE -> (value as? Number)?.toFloat() ?: 1f
        java.lang.Double.TYPE -> (value as? Number)?.toDouble() ?: 1.0
        Character.TYPE -> (value as? Char) ?: ' '
        else -> if (type.isInstance(value)) value else defaultValueOf(type)
    }

    private fun defaultValueOf(type: Class<*>): Any? = when (type) {
        Void.TYPE -> null
        java.lang.Boolean.TYPE -> false
        Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Byte.TYPE -> 0.toByte()
        Character.TYPE -> ' '
        else -> null
    }

    private fun forward(method: Method, argv: Array<Any?>): Any? = try {
        method.invoke(real, *argv)
    } catch (e: java.lang.reflect.InvocationTargetException) {
        throw (e.targetException ?: e)
    } catch (e: IllegalAccessException) {
        // hidden API 拒绝反射调用：明确上报，让上层把 Hook 标为不可用
        throw IllegalStateException("$label.${method.name} 反射被拒（hidden API）：${e.message}", e)
    }

    companion object {
        /**
         * `intercept` 的哨兵返回值：**已处理，不要转发**。
         *
         * 为什么需要：void 方法（`setServiceForeground`、`stopServiceToken` 这类）
         * 无法用"返回非 null"表达"拦下了"，null 又等于"继续转发"。不区分的话，
         * 前台服务的调用仍会打到系统，AMS 以 "Service not registered" 抛异常。
         */
        val HANDLED: Any = Any()

        /**
         * `intercept` 的哨兵返回值：**让代理抛异常给调用方**。
         *
         * 和 [HANDLED] 的区别：HANDLED 是"已处理、给个默认返回值"，
         * THROW 是"明确失败、把异常抛出去"。有些客户端只认异常路径
         * （Play Store 的 FDL binder 通道就是这样：返回 false 它会当成
         * gRPC 层的普通失败，只有抛异常才会回退到直连 HTTP）。
         */
        val THROW: Any = Any()

        fun create(
            interfaceName: String,
            real: Any,
            label: String,
            log: (String) -> Unit,
            intercept: (Method, Array<Any?>) -> Any?,
        ): Any? {
            val iface = HiddenApi.forName(interfaceName) ?: run {
                log("$label 接口不存在：$interfaceName")
                return null
            }
            return runCatching {
                Proxy.newProxyInstance(
                    iface.classLoader,
                    arrayOf(iface),
                    FrameworkProxy(real, label, log, intercept),
                )
            }.getOrElse {
                log("$label 代理创建失败：${it.javaClass.simpleName}: ${it.message}")
                null
            }
        }
    }


}
