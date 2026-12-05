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
    /** 容器自己的账号存储：登录成功后由 guest 写入，之后由本注入器读出来给它自己看。 */
    private val store: ContainerAccounts? = null,
    /** 拉起 microG 登录页需要它。 */
    private val context: android.content.Context? = null,
) {

    data class Result(val installed: Boolean, val note: String, val methods: Int = 0)

    /**
     * 需要接管的 transaction 常量名（按 AIDL 方法名）。
     * 具体 code 在运行期从 `IAccountManager$Stub` 的 `TRANSACTION_*` 静态字段读取，
     * 因此不同 Android 版本不需要改代码。
     */
    private val MICROG_PACKAGE = "com.google.android.gms"
    private val MICROG_LOGIN_ACTIVITY = "org.microg.gms.auth.login.LoginActivity"

    private val handledMethods = listOf(
        "getAccountsAsUser",
        "getAccountsForPackage",
        "getAccountsByTypeForPackage",
        "getAccounts",
        // 写路径：microG 登录成功后会把账号/密码/token 写进 AccountManager。
        // 宿主系统没有 com.google 的 authenticator，不接管这些方法登录就永远"落地失败"。
        "addAccountExplicitly",
        "removeAccountExplicitly",
        "setPassword",
        "getPassword",
        "setAuthToken",
        "peekAuthToken",
        "clearPassword",
        "setUserData",
        "getUserData",
        "getUserDataWithUser",
        "getAuthTokenLabel",
    )

    /**
     * `IAccountManager` 的 transaction code（取自设备 framework.jar 中
     * `IAccountManager$Stub.getTransactionName(int)` 的反编译结果，API 35）。
     *
     * 只保留本类真正实现了应答的方法；`getAuthToken` / `getAccountsByFeatures`
     * 需要和 Authenticator 交互，暂不接管（让它转发给系统，失败也好过我们回错包）。
     */
    private val knownCodes = linkedMapOf(
        1 to "getPassword",
        2 to "getUserData",
        4 to "getAccountsForPackage",
        5 to "getAccountsByTypeForPackage",
        6 to "getAccountsAsUser",
        10 to "addAccountExplicitly",
        12 to "removeAccountExplicitly",
        15 to "peekAuthToken",
        16 to "setAuthToken",
        17 to "setPassword",
        18 to "clearPassword",
        19 to "setUserData",
        28 to "getAuthTokenLabel",
    )

    /** 观察到的未接管 transaction code（排查 Play Store 登录流程用）。 */
    private val observedCodes = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    private var authRequests = 0

    /** 尝试用 AIDL 生成的 `getTransactionName` 反查方法名（API 33+ 才有）。 */
    private fun transactionName(code: Int): String = runCatching {
        val stub = Class.forName("android.accounts.IAccountManager\$Stub")
        val m = stub.getMethod("getTransactionName", Int::class.javaPrimitiveType)
        m.invoke(null, code) as? String
    }.getOrNull() ?: "?"

    fun observedSummary(): String =
        observedCodes.entries.sortedByDescending { it.value }.take(12)
            .joinToString(" ") { "c${it.key}×${it.value}" }

    fun install(): Result {
        val mode = HiddenApi.status
        if (!mode.usable) return Result(false, "字段访问不可用：${mode.note}")

        val stub = HiddenApi.forName("android.accounts.IAccountManager\$Stub")
            ?: return Result(false, "找不到 IAccountManager\$Stub")

        val codes = LinkedHashMap<Int, String>()
        handledMethods.forEach { name ->
            HiddenApi.getStaticInt(stub, "TRANSACTION_$name")?.let { codes[it] = name }
        }
        if (codes.isEmpty()) {
            // Android 14+ 的 AIDL 生成代码把 TRANSACTION_* 常量内联进 onTransact/Proxy，
            // 静态字段被删掉，反射一律读不到（本项目的 NotificationBridge 也栽在这里）。
            // 这张表是从设备的 framework.jar 里 `IAccountManager$Stub.getTransactionName()`
            // 反编译出来的真实 code，版本不匹配时最多是"没接管"，不会应答错包。
            knownCodes.forEach { (code, name) ->
                if (name in handledMethods) codes[code] = name
            }
            if (codes.isNotEmpty()) {
                log("account: TRANSACTION 常量已内联，改用 code 表（${codes.size} 项）")
            }
        }
        if (codes.isEmpty()) return Result(false, "未读到任何 TRANSACTION_* 常量")

        val serviceManager = HiddenApi.forName("android.os.ServiceManager")
            ?: return Result(false, "找不到 ServiceManager")
        @Suppress("UNCHECKED_CAST")
        val cache = HiddenApi.getStaticObject(serviceManager, "sCache") as? MutableMap<String, Any>
            ?: return Result(false, "sCache 不可用（尚未初始化）")

        val real = realBinder(serviceManager)
        if (real == null) return Result(false, "拿不到真实 account 服务，无法透传")

        val handlers = codes.mapValues { (code, name) ->
            { data: Parcel, reply: Parcel? -> handle(code, name, data, reply) }
        }
        // Play Store 点「登录」时走的是 startAddAccountSession / getAuthToken（实测 code 42 / 22），
        // 这两个方法需要和真正的 Authenticator 交互，我们接不了 —— 直接把 microG 的登录页拉起来。
        val addAccountCodes = setOf(42, 22)
        // 观察未接管的 code：Play Store 点「登录」时到底调了哪个账号方法
        val allHandlers = HashMap<Int, (Parcel, Parcel?) -> Boolean>(handlers)
        addAccountCodes.forEach { code ->
            allHandlers[code] = { data: Parcel, reply: Parcel? ->
                handle(code, "addAccount", data, reply)
            }
        }
        val tap = BinderTap(
            real,
            DESCRIPTOR,
            allHandlers,
            "account",
            log = log,
            observer = { code ->
                if (code !in codes) {
                    observedCodes.merge(code, 1, Int::plus)
                    if (observedCodes.size <= 20) {
                        log("account ← 未接管 code=$code（${transactionName(code)}）")
                    }
                }
            },
        )
        cache[ACCOUNT_SERVICE] = tap
        log("account 服务已注入：${codes.values.joinToString(",")}")
        return Result(true, "已接管 ${codes.size} 个账号查询方法", codes.size)
    }

    /**
     * 取出 parcel 里描述符之后的全部字符串参数。
     *
     * 不走 `setDataPosition` + `readXxx` 的原因：API 35 的 interface token 后面
     * 多出 4 字节标记，固定偏移会错位（实测把描述符本身当成账号名）。
     * `AidlParcel.strings16` 扫出来的是真实字符串序列，顺序与 AIDL 参数一致：
     * 描述符 → Account.name → Account.type → 其余参数。
     */
    /**
     * 处理"要账号 / 要 token"的请求。
     *
     * `getAuthToken` 的契约是：结果通过第一个参数 `IAccountManagerResponse` 异步回传，
     * Bundle 里要么是 `KEY_AUTHTOKEN`，要么是 `KEY_INTENT`（需要用户交互时）。
     */
    private fun handleAuthRequest(code: Int, data: Parcel, args: List<String>) {
        val response = firstBinder(data)
        val type = args.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "com.google"
        val tokenType = args.getOrNull(2).orEmpty()
        authRequests++
        if (authRequests <= 6) log("account: auth 请求参数=$args（共 ${authRequests} 次）")

        val account = store?.list()?.firstOrNull { it.type == type }
        // tokenType 为空时（Play Store 的 startAddAccountSession 就是这样）用账号唯一的 token
        val token = account?.let {
            store?.peekToken(it, tokenType)
                ?: if (tokenType.isBlank()) store?.singleToken(it)?.second else null
        }

        val bundle = android.os.Bundle()
        if (account != null && !token.isNullOrBlank()) {
            bundle.putString(android.accounts.AccountManager.KEY_ACCOUNT_NAME, account.name)
            bundle.putString(android.accounts.AccountManager.KEY_ACCOUNT_TYPE, account.type)
            bundle.putString(android.accounts.AccountManager.KEY_AUTHTOKEN, token)
            log("account: getAuthToken($tokenType) → 容器账号 ${account.name} 的已有 token")
        } else {
            val intent = loginIntent()
            if (intent != null) {
                bundle.putParcelable(android.accounts.AccountManager.KEY_INTENT, intent)
            }
            account?.let {
                bundle.putString(android.accounts.AccountManager.KEY_ACCOUNT_NAME, it.name)
                bundle.putString(android.accounts.AccountManager.KEY_ACCOUNT_TYPE, it.type)
            }
            log(
                "account: ${if (code == 42) "startAddAccountSession" else "getAuthToken"}" +
                    "(tokenType='$tokenType') → 回 KEY_INTENT（账号=${account?.name ?: "无"}）",
            )
        }

        if (response != null) {
            respond(response, bundle)
        } else {
            // 拿不到回调通道（签名变化）：退回"自己拉起登录页"
            launchMicrogLogin(args)
        }
    }

    /**
     * 取出 AIDL 调用里的第一个 strong binder（`IAccountManagerResponse`）。
     *
     * `readInterfaceToken` 不在公开 SDK 里，改用"从偏移 0 开始扫 strong binder"：
     * 描述符是字符串（不是 binder），所以第一次 readStrongBinder 拿到的就是第一个参数。
     */
    private fun firstBinder(data: Parcel): IBinder? = runCatching {
        data.setDataPosition(0)
        // 跳过 interface token：写死的 4 字节长度 + 字符串 + 2 个 NUL
        val tokenLen = data.readInt()
        if (tokenLen in 1..512) {
            data.setDataPosition(Math.min(tokenLen * 2 + 4, data.dataSize()))
        }
        data.readStrongBinder()
    }.getOrNull()

    /** 通过隐藏的 `IAccountManagerResponse.Stub.asInterface(...)` 回调结果。 */
    private fun respond(binder: IBinder, bundle: android.os.Bundle) {
        runCatching {
            val stub = Class.forName("android.accounts.IAccountManagerResponse\$Stub")
            val iface = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                ?: return
            iface.javaClass.getMethod("onResult", android.os.Bundle::class.java)
                .invoke(iface, bundle)
        }.onFailure {
            log("account: 回包失败 ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /** 容器里的 microG 登录页 Intent（交给调用方去 startActivity）。 */
    private fun loginIntent(): android.content.Intent? {
        val ctx = context ?: return null
        return android.content.Intent().apply {
            setClassName(ctx, "com.tony.opengbox.core.engine.proxy.ProxyActivity")
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(
                com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_PACKAGE,
                MICROG_PACKAGE,
            )
            putExtra(
                com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_COMPONENT,
                "$MICROG_PACKAGE/$MICROG_LOGIN_ACTIVITY",
            )
        }
    }

    /** 拉起容器里的 microG 登录页（org.microg.gms.auth.login.LoginActivity）。 */
    private fun launchMicrogLogin(args: List<String>) {
        val ctx = context ?: return
        val type = args.getOrNull(1) ?: ""
        log("account: 拉起 microG 登录页（账号类型='$type'）")
        runCatching {
            val intent = android.content.Intent().apply {
                setClassName(ctx, "com.tony.opengbox.core.engine.proxy.ProxyActivity")
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(
                    com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_PACKAGE,
                    MICROG_PACKAGE,
                )
                putExtra(
                    com.tony.opengbox.core.engine.proxy.ProxyActivity.EXTRA_COMPONENT,
                    "$MICROG_PACKAGE/$MICROG_LOGIN_ACTIVITY",
                )
            }
            ctx.startActivity(intent)
        }.onFailure { log("account: 拉起 microG 登录页失败 ${it.javaClass.simpleName}: ${it.message}") }
    }

    private fun stringArgs(data: Parcel): List<String> {
        val bytes = runCatching { data.marshall() }.getOrNull() ?: return emptyList()
        val strings = AidlParcel.strings16(bytes).map { it.value }
        val at = strings.indexOfFirst { it == DESCRIPTOR }
        return if (at >= 0) strings.drop(at + 1) else strings
    }

    private fun accountOf(args: List<String>): android.accounts.Account? {
        val name = args.getOrNull(0) ?: return null
        val type = args.getOrNull(1) ?: return null
        if (name.isEmpty() || type.isEmpty()) return null
        if (name == DESCRIPTOR) return null
        return android.accounts.Account(name, type)
    }

    private fun handle(code: Int, method: String, data: Parcel, reply: Parcel?): Boolean {
        if (reply == null) return false
        val args = stringArgs(data)
        val account = accountOf(args)
        // 「添加账号 / 取 token」：系统侧没有 com.google 的 authenticator。
        // 正确做法是像真的 authenticator 一样**通过 response 回调**回包：
        // - 容器里有账号且该 token 类型已有值 → 直接把 token 交给调用方；
        // - 否则回 `KEY_INTENT`（容器里的 microG 登录页），由调用方自己拉起来。
        if (code == 42 || code == 22 || method == "addAccount" || method == "getAuthToken") {
            handleAuthRequest(code, data, args)
            reply.writeNoException()
            return true
        }
        return when (method) {
            "addAccountExplicitly" -> {
                val password = args.getOrNull(2)
                val ok = account != null && (store?.add(account, password, null) ?: false)
                reply.writeNoException()
                reply.writeInt(if (ok) 1 else 0)
                log("account.addAccountExplicitly ${account?.name}/${account?.type} → $ok")
                true
            }

            "removeAccountExplicitly" -> {
                val ok = account != null && (store?.remove(account) ?: false)
                reply.writeNoException()
                reply.writeInt(if (ok) 1 else 0)
                log("account.removeAccountExplicitly ${account?.name} → $ok")
                true
            }

            "setPassword" -> {
                if (account != null) store?.setPassword(account, args.getOrNull(2))
                reply.writeNoException()
                true
            }

            "clearPassword" -> {
                if (account != null) store?.setPassword(account, null)
                reply.writeNoException()
                true
            }

            "getPassword" -> {
                reply.writeNoException()
                reply.writeString(account?.let { store?.password(it) })
                true
            }

            "setAuthToken" -> {
                val type = args.getOrNull(2)
                val token = args.getOrNull(3)
                if (account != null && type != null) store?.setToken(account, type, token)
                reply.writeNoException()
                log("account.setAuthToken ${account?.name} type=$type len=${token?.length ?: 0}")
                true
            }

            "peekAuthToken" -> {
                val type = args.getOrNull(2)
                reply.writeNoException()
                reply.writeString(account?.let { a -> type?.let { store?.peekToken(a, it) } })
                true
            }

            "setUserData" -> {
                val key = args.getOrNull(2)
                val value = args.getOrNull(3)
                if (account != null && key != null) store?.setUserData(account, key, value)
                reply.writeNoException()
                true
            }

            "getUserData", "getUserDataWithUser" -> {
                val key = args.getOrNull(2)
                reply.writeNoException()
                reply.writeString(account?.let { a -> key?.let { store?.userData(a, it) } })
                true
            }

            "getAuthTokenLabel" -> {
                reply.writeNoException()
                reply.writeString("Google")
                true
            }

            else -> {
                val requested = AccountQuery.pickType(args, method)
                val merged = LinkedHashMap<String, android.accounts.Account>()
                runCatching { accountsProvider() }.getOrDefault(emptyList()).forEach {
                    merged["${it.name}\u0000${it.type}"] = it
                }
                store?.list()?.forEach { merged["${it.name}\u0000${it.type}"] = it }
                val matched = if (requested.isNullOrEmpty()) {
                    merged.values.toList()
                } else {
                    merged.values.filter { it.type == requested }
                }
                reply.writeNoException()
                reply.writeTypedArray(matched.toTypedArray(), 0)
                log("account.$method type=${requested ?: "*"} → ${matched.size} 个")
                true
            }
        }
    }

    private fun requestedType(method: String, data: Parcel): String? =
        AccountQuery.pickType(stringArgs(data), method)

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
     * @param strings 字符串序列。带不带描述符都可以：运行期 `stringArgs` 已剥掉描述符，
     *                而单测/旧调用传入的是「描述符 + 参数」。这里按首项是否是描述符自动对齐。
     *
     * AIDL 里 null 字符串**不会写进 parcel**，所以"有没有类型参数"只能靠剩余参数个数判断：
     * `getAccountsAsUser(type, userId, opPackageName)` 里 type 为 null 时只剩一个字符串，
     * 若还按固定下标取，会把调用方包名当成账号类型（表现为 `getAccountsByType` 正常、
     * 而 `getAccounts()` 返回空）。
     */
    fun pickType(strings: List<String>, method: String): String? {
        if (typeArgIndex(method) == null) return null
        val skip = if (strings.firstOrNull() == AccountServiceInjector.DESCRIPTOR) 1 else 0
        val args = if (skip == 1) strings.drop(1) else strings
        return when (method) {
            // (accountType, userId, opPackageName)
            "getAccountsAsUser" -> if (args.size >= 2) args[0].takeIf { it.isNotEmpty() } else null
            // (type, packageName, opPackageName)
            "getAccountsByTypeForPackage" -> if (args.size >= 2) args[0].takeIf { it.isNotEmpty() } else null
            // (packageName, uid, accountType)
            "getAccountsForPackage" -> if (args.size >= 3) args.last().takeIf { it.isNotEmpty() } else null
            // (accountType, opPackageName)
            "getAccounts" -> if (args.size >= 2) args[0].takeIf { it.isNotEmpty() } else null
            else -> null
        }
    }
}
