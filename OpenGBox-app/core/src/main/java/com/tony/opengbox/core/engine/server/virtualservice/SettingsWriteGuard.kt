package com.tony.opengbox.core.engine.server.virtualservice

import android.content.Context
import android.net.Uri
import android.os.IBinder
import android.os.Parcel

/**
 * 容器里的**系统 Settings 写入口接管**。
 *
 * 问题（实测依据，见 docs/46）：
 * guest 跑在宿主进程里，Play Store 写 `Settings.Global/Secure` 时带的是宿主真实 uid，
 * 系统 SettingsProvider 按 `WRITE_SECURE_SETTINGS` 检查就抛：
 *
 * ```
 * SecurityException: Permission denial, must have one of:
 *   [android.permission.WRITE_SECURE_SETTINGS]
 *   at SettingsProvider.insertGlobalSetting(SettingsProvider.java:1501)
 * ```
 *
 * 而真机上 Play Store 是特权应用、有这个权限，写一定成功。
 * 实测 Play Store 每轮启动约 60 秒后撞上这条（`VerifyApps: 更新 consent 失败`），
 * 之后彻底静默、不再发任何网络请求 —— 这就是首页一直转圈的直接原因。
 *
 * R21 试过在 `AmHook.getContentProvider("settings")` 里返回自造 holder，
 * 但**不生效**：Play Store 用的是 `ContentResolver` 里已缓存的
 * `IContentProvider`，不再走 `ActivityThread.acquireProvider`。
 *
 * 本类改从更底层接管：把 `Settings$NameValueCache` 的 `mProviderHolder.mContentProvider`
 * 换成一个包装 binder —— 写事务自己应答，其余全部原样转发。
 *
 * ```
 * IContentProvider 事务号（API 35 framework 实测）
 *   QUERY_TRANSACTION        = 1
 *   INSERT_TRANSACTION       = 3
 *   DELETE_TRANSACTION       = 4
 *   UPDATE_TRANSACTION       = 10
 *   CALL_TRANSACTION         = 21   ← Settings 的 putString/insertGlobalSetting 走这个
 *   BULK_INSERT_TRANSACTION  = 13
 * ```
 */
object SettingsWriteGuard {

    /** `IContentProvider.CALL_TRANSACTION`（API 35 实测值）。 */
    private const val CALL_TRANSACTION = 21

    /** 写类 call 方法名前缀（Settings 内部就是这么命名的）。 */
    private val WRITE_PREFIXES = listOf(
        "PUT", "INSERT", "MUTATE", "SET", "DELETE", "RESET", "CLEAR",
    )

    /**
     * 把 `Settings$NameValueCache.mProviderHolder.mContentProvider` 换成我们的包装。
     *
     * 三个缓存（Global / Secure / System）都要换 —— 它们各自一个 NameValueCache。
     *
     * @return 成功替换的个数
     */
    fun install(context: Context, log: (String) -> Unit = {}): Int {
        var done = 0
        listOf(
            "android.provider.Settings\$Global",
            "android.provider.Settings\$Secure",
            "android.provider.Settings\$System",
        ).forEach { className ->
            runCatching {
                val cls = Class.forName(className)
                val field = cls.getDeclaredField("sNameValueCache")
                field.isAccessible = true
                val cache = field.get(null) ?: return@runCatching
                if (wrapCache(cache, context)) done++
            }.onFailure {
                log("Settings 写入口：$className 接管失败 ${it.javaClass.simpleName}: ${it.message?.take(80)}")
            }
        }
        log("Settings 写入口：已接管 $done / 3（Global/Secure/System）")
        return done
    }

    /** 换掉一个 NameValueCache 里的 provider binder。 */
    private fun wrapCache(cache: Any, context: Context): Boolean {
        val holderField = runCatching {
            cache.javaClass.getDeclaredField("mProviderHolder")
        }.getOrNull() ?: return false
        holderField.isAccessible = true
        val holder = holderField.get(cache) ?: return false

        val providerField = runCatching {
            holder.javaClass.getDeclaredField("mContentProvider")
        }.getOrNull() ?: return false
        providerField.isAccessible = true
        val originalInterface = providerField.get(holder)
        val original = (originalInterface as? android.os.IInterface)?.asBinder()
            ?: originalInterface as? IBinder
        // 已经是我们的包装就不重复包
        if (original is GuardBinder) return false

        // mContentProvider 的声明类型是 IContentProvider（接口）。我们的 Binder 实现不了
        // 那个接口（它是 @hide AIDL），但 ContentResolver 只把 mContentProvider 当 IBinder 用
        //（query/call 都是 transact），所以必要的话走"原地替换字段"用接口代理包一层。
        val iface = Class.forName("android.content.IContentProvider")
        val guard = java.lang.reflect.Proxy.newProxyInstance(
            iface.classLoader,
            arrayOf(iface),
        ) { _, method, args ->
            when (method.name) {
                "asBinder" -> GuardBinder(original, context)
                "toString" -> "OpenGBoxSettingsGuard(proxy)"
                "hashCode" -> System.identityHashCode(holder)
                "equals" -> false
                "call" -> {
                    val strings = args.orEmpty().filterIsInstance<String>()
                    val methodName = strings.firstOrNull { it.startsWith("GET_") || it.startsWith("PUT_") }
                    val at = strings.indexOf(methodName)
                    val key = strings.getOrNull(at + 1)
                    if (methodName != null) {
                        ContainerSettingsProvider.provider(context).call(methodName, key,
                            args.orEmpty().filterIsInstance<android.os.Bundle>().firstOrNull())
                    } else if (originalInterface != null) method.invoke(originalInterface, *(args ?: emptyArray())) else null
                }
                else -> if (originalInterface != null) method.invoke(originalInterface, *(args ?: emptyArray()))
                    else invokeDelegate(original, method, args)
            }
        }
        providerField.set(holder, guard)
        return true
    }

    /** 对非 asBinder 的接口方法，退回到原始 binder 上按名字反射（几乎不会被调用）。 */
    private fun invokeDelegate(original: IBinder?, method: java.lang.reflect.Method, args: Array<Any?>?): Any? {
        // ContentResolver 实际只用 asBinder + transact，其余方法给它默认值
        return when (method.returnType) {
            Void.TYPE -> null
            java.lang.Boolean.TYPE -> false
            Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            else -> null
        }
    }

    /**
     * 真正的拦截点：包一层 binder，`CALL_TRANSACTION` 里判断是不是写操作。
     *
     * 读操作（`QUERY_TRANSACTION`、`CALL_TRANSACTION` 的 GET 类）原样转发给系统。
     */
    class GuardBinder(
        private val target: IBinder?,
        private val context: Context,
    ) : android.os.Binder() {

        override fun getInterfaceDescriptor(): String? =
            runCatching { target?.interfaceDescriptor }.getOrNull()
                ?: "android.content.IContentProvider"

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == CALL_TRANSACTION) {
                val r = handleCall(data, reply)
                if (r != null) return r
            }
            val t = target ?: return false
            runCatching { data.setDataPosition(0) }
            return runCatching { t.transact(code, data, reply, flags) }.getOrDefault(false)
        }

        /**
         * 处理 `IContentProvider.call(attributionSource, method, arg, extras)`。
         *
         * 参数布局（API 31+）：
         * ```
         * writeInterfaceToken(...)
         * AttributionSource.writeToParcel  // 变长，字段随版本变
         * writeString(method)
         * writeString(arg)
         * extras (Bundle，可能缺省)
         * ```
         *
         * `AttributionSource` 的 parcel 布局随版本变化，硬编码偏移不稳。
         * 这里用**扫描法**：从 token 之后开始，逐个位置尝试把后面读成 String，
         * 找到第一个「像 Settings 写命令」的字符串（PUT_/INSERT_/... 开头）。
         * 找不到就返回 null 让调用方透传。
         *
         * 这样做的好处：无论 AttributionSource 塞了几个字段，都能定位到 method，
         * 而且误判时只是"没拦到"，不会破坏正常请求。
         */
        private fun handleCall(data: Parcel, reply: Parcel?): Boolean? = runCatching {
            data.enforceInterface("android.content.IContentProvider")
            val startPos = data.dataPosition()
            val method = findCallMethod(data)
            if (method == null) {
                data.setDataPosition(startPos)
                return null
            }
            if (!isWriteMethod(method)) return null

            writeCount++
            if (writeCount <= 8) {
                com.tony.opengbox.core.engine.logger.Logger.i(
                    "Settings 写入放行：$method（容器内视为成功）",
                )
            }
            val r = reply
            if (r != null) {
                runCatching {
                    r.writeNoException()
                    r.writeInt(1)   // 1 = 有 Bundle 返回
                    android.os.Bundle.EMPTY.writeToParcel(r, 0)
                }
            }
            true
        }.getOrNull()

        /**
         * 在 parcel 里找第一个「Settings 写命令」字符串。
         *
         * 做法：从当前位置起逐个 4 字节偏移尝试 `readString`，读到就判断前缀。
         * 命中即返回并把位置留在该字符串之后。
         */
        private fun findCallMethod(data: Parcel): String? {
            val base = data.dataPosition()
            val limit = data.dataSize()
            var off = base
            while (off + 4 <= limit) {
                runCatching { data.setDataPosition(off) }.getOrElse { return null }
                val s = runCatching { data.readString() }.getOrNull()
                if (s != null && s.isNotEmpty() && looksLikeMethod(s)) {
                    return s
                }
                off += 4
            }
            return null
        }

        /** 形如 `PUT_global` / `INSERT_secure` / `GET_global` 的 call 方法名。 */
        private fun looksLikeMethod(s: String): Boolean {
            if (s.length < 4 || s.length > 40) return false
            if (!s[0].isUpperCase()) return false
            val head = s.substringBefore('_')
            return head in setOf("PUT", "INSERT", "MUTATE", "SET", "DELETE", "RESET", "CLEAR", "GET", "LIST")
        }

        private fun isWriteMethod(method: String): Boolean {
            val m = method.uppercase()
            return WRITE_PREFIXES.any { m.startsWith(it) }
        }

        private var writeCount = 0
    }
}
