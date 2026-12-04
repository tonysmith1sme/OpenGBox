package com.tony.opengbox.core.account

import android.accounts.Account
import android.os.IBinder
import android.os.Parcel
import com.tony.opengbox.core.engine.servicehook.BinderTap
import com.tony.opengbox.core.engine.reflect.HiddenApi
import com.tony.opengbox.core.engine.gms.proxy.parcel.AidlParcel
import com.tony.opengbox.core.engine.reflect.*
import com.tony.opengbox.core.engine.servicehook.*
/**
 * 账号服务注入（计划里的 T5.1）。
 *
 * 问题：`AccountBridge` 只打通了**数据面**（宿主侧能列出账号），容器内的 guest
 * 调 `AccountManager.getAccountsByType("com.google")` 拿到的还是系统的空结果——
 * 因为它走的是系统 `account` 服务，与 GMS 无关。
 *
 * 做法：把 `ServiceManager.sCache["account"]` 换成 [BinderTap]。
 * `AccountManager.get(context)` 每次都从 `ServiceManager` 取服务（不像 PM/AM 有静态缓存），
 * 所以只要在容器页启动前注入，guest 之后的调用就都落到我们这里。
 *
 * 只接管 `getAccounts*` 这一组（回包都是 `Account[]`）；其余 code 原样透传给真实服务，
 * 保证不改变其它账号行为（加账号、取 token、删账号等）。
 */
class AccountServiceInjector(
    private val accountsProvider: () -> List<Account>,
    private val log: (String) -> Unit = {},
) {

    data class Result(val installed: Boolean, val note: String, val methods: Int = 0)

    /**
     * 需要接管的 transaction 常量名（按 AIDL 方法名）。
     * 具体 code 在运行期从 `IAccountManager$Stub` 的 `TRANSACTION_*` 静态字段读取，
     * 因此不同 Android 版本不需要改代码。
     */
    private val handledMethods = listOf(
        "getAccountsAsUser",
        "getAccountsForPackage",
        "getAccountsByTypeForPackage",
        "getAccounts",
    )

    fun install(): Result {
        val mode = HiddenApi.status
        if (!mode.usable) return Result(false, "字段访问不可用：${mode.note}")

        val stub = HiddenApi.forName("android.accounts.IAccountManager\$Stub")
            ?: return Result(false, "找不到 IAccountManager\$Stub")

        val codes = LinkedHashMap<Int, String>()
        handledMethods.forEach { name ->
            HiddenApi.getStaticInt(stub, "TRANSACTION_$name")?.let { codes[it] = name }
        }
        if (codes.isEmpty()) return Result(false, "未读到任何 TRANSACTION_* 常量")

        val serviceManager = HiddenApi.forName("android.os.ServiceManager")
            ?: return Result(false, "找不到 ServiceManager")
        @Suppress("UNCHECKED_CAST")
        val cache = HiddenApi.getStaticObject(serviceManager, "sCache") as? MutableMap<String, Any>
            ?: return Result(false, "sCache 不可用（尚未初始化）")

        val real = realBinder(serviceManager)
        if (real == null) return Result(false, "拿不到真实 account 服务，无法透传")

        val handlers = codes.mapValues { (_, name) ->
            { data: Parcel, reply: Parcel? -> handle(name, data, reply) }
        }
        val tap = BinderTap(real, DESCRIPTOR, handlers, "account", log = log)
        cache[ACCOUNT_SERVICE] = tap
        log("account 服务已注入：${codes.values.joinToString(",")}")
        return Result(true, "已接管 ${codes.size} 个账号查询方法", codes.size)
    }

    private fun handle(method: String, data: Parcel, reply: Parcel?): Boolean {
        if (reply == null) return false
        val requested = requestedType(method, data)
        val all = runCatching { accountsProvider() }.getOrDefault(emptyList())
        val matched = if (requested.isNullOrEmpty()) {
            all
        } else {
            all.filter { it.type == requested }
        }
        reply.writeNoException()
        reply.writeTypedArray(matched.toTypedArray(), 0)
        log("account.$method 请求 type=${requested ?: "*"} → 返回 ${matched.size} 个")
        return true
    }

    private fun requestedType(method: String, data: Parcel): String? {
        val bytes = runCatching { data.marshall() }.getOrNull() ?: return null
        // strings16 的第 0 项是接口描述符
        val strings = AidlParcel.strings16(bytes).map { it.value }
        return AccountQuery.pickType(strings, method)
    }

    private fun realBinder(serviceManager: Class<*>): IBinder? {
        val fromCache = runCatching {
            HiddenApi.method(serviceManager, "getService", String::class.java)
                ?.invoke(null, ACCOUNT_SERVICE) as? IBinder
        }.getOrNull()
        return fromCache
    }

    companion object {
        const val DESCRIPTOR = "android.accounts.IAccountManager"
        const val ACCOUNT_SERVICE = "account"
    }
}

/**
 * 账号查询参数的纯逻辑部分（可单测）：
 * `IAccountManager` 各查询方法的参数顺序不同，账号类型所在的字符串下标也不同。
 */
object AccountQuery {

    /** @return 账号类型在处理 "接口描述符之后的字符串序列" 里的下标；null 表示该方法不区分类型 */
    fun typeArgIndex(method: String): Int? = when (method) {
        "getAccountsAsUser" -> 0 // (accountType, userId, opPackageName)
        "getAccountsForPackage" -> 2 // (packageName, uid, accountType)
        "getAccountsByTypeForPackage" -> 0 // (type, packageName, opPackageName)
        "getAccounts" -> 0 // (accountType, opPackageName)
        else -> null
    }

    /**
     * @param strings 含接口描述符的完整字符串序列（第 0 项是描述符）
     */
    fun pickType(strings: List<String>, method: String): String? {
        val index = typeArgIndex(method) ?: return null
        return strings.getOrNull(index + 1)?.takeIf { it.isNotEmpty() }
    }
}
