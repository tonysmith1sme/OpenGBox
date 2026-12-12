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
        // 认证链路：结果走 `IAccountManagerResponse.onResult(Bundle)`，不是 transaction 回包。
        "getAuthToken",
        "addAccount",
        "startAddAccountSession",
        "startUpdateCredentialsSession",
        // 能力/特征查询：Play Store 靠它判断"这个账号能不能用于商店"。
        "hasFeatures",
        "getAccountByTypeAndFeatures",
        "getAccountsByFeatures",
        // 观察者与杂项：系统侧没有 com.google 账号，转发过去只会抛 SecurityException。
        "registerAccountListener",
        "unregisterAccountListener",
        "invalidateAuthToken",
        "updateAppPermission",
        "getAuthenticatorTypes",
        "setAccountVisibility",
        "getAccountVisibility",
        "removeAccountAsUser",
        "addAccountExplicitlyWithVisibility",
        "updateCredentials",
    )

    /**
     * 回调式方法：AIDL 签名里第一个参数是 `IAccountManagerResponse`。
     */
    private val callbackMethods = setOf(
        "getAuthToken",
        "addAccount",
        "startAddAccountSession",
        "startUpdateCredentialsSession",
        "updateCredentials",
        "hasFeatures",
        "getAccountsByFeatures",
        "getAccountByTypeAndFeatures",
        "getAuthTokenLabel",
        "removeAccountAsUser",
    )

    /**
     * `IAccountManager` 的 transaction code（取自设备 `/system/framework/framework.jar`
     * 里 `IAccountManager$Stub.getDefaultTransactionName(int)` 的反解，API 35）。
     *
     * **通常用不到**：只有运行期既读不到 `TRANSACTION_*` 静态字段、也反查不到方法名时才兜底。
     * 历史教训：照着"猜"的 code 表接管（42 当 addAccount）会把
     * `registerAccountListener` 当成登录请求应答，Play Store 因此永远拿不到 token。
     */
    private val knownCodes = linkedMapOf(
        1 to "getPassword",
        2 to "getUserData",
        3 to "getAuthenticatorTypes",
        4 to "getAccountsForPackage",
        5 to "getAccountsByTypeForPackage",
        6 to "getAccountsAsUser",
        7 to "hasFeatures",
        8 to "getAccountByTypeAndFeatures",
        9 to "getAccountsByFeatures",
        10 to "addAccountExplicitly",
        11 to "removeAccountAsUser",
        12 to "removeAccountExplicitly",
        14 to "invalidateAuthToken",
        15 to "peekAuthToken",
        16 to "setAuthToken",
        17 to "setPassword",
        18 to "clearPassword",
        19 to "setUserData",
        20 to "updateAppPermission",
        21 to "getAuthToken",
        22 to "addAccount",
        24 to "updateCredentials",
        28 to "getAuthTokenLabel",
        32 to "startAddAccountSession",
        33 to "startUpdateCredentialsSession",
        38 to "addAccountExplicitlyWithVisibility",
        39 to "setAccountVisibility",
        40 to "getAccountVisibility",
        42 to "registerAccountListener",
        43 to "unregisterAccountListener",
    )

    /** 观察到的未接管 transaction code（排查 Play Store 登录流程用）。 */
    private val observedCodes = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    private var authRequests = 0
    private val authenticator by lazy { context?.let { AuthenticatorSession(it) } }

    /** 尝试反查 transaction code 对应的 AIDL 方法名（Android 13+ 的 Stub 自带名字表）。 */
    private fun transactionName(code: Int): String = runCatching {
        val stub = Class.forName("android.accounts.IAccountManager\$Stub")
        for (method in listOf("getDefaultTransactionName", "getTransactionName")) {
            val m = runCatching {
                stub.getMethod(method, Int::class.javaPrimitiveType)
            }.getOrNull() ?: continue
            (runCatching { m.invoke(null, code) as? String }.getOrNull())?.let { return it }
        }
        "?"
    }.getOrDefault("?")

    /**
     * code → 方法名。顺序：静态字段 → Stub 自带名字表 → 内置表（API 35 实测）。
     * 拿错表比不接管更糟，所以内置表排最后。
     */
    private fun resolveCodes(stub: Class<*>): Pair<Map<Int, String>, String> {
        val fromFields = LinkedHashMap<Int, String>()
        handledMethods.forEach { name ->
            HiddenApi.getStaticInt(stub, "TRANSACTION_$name")?.let { fromFields[it] = name }
        }
        if (fromFields.isNotEmpty()) return fromFields to "TRANSACTION_* 静态字段"

        val max = runCatching {
            stub.getMethod("getMaxTransactionId").invoke(null) as? Int
        }.getOrNull()
        if (max != null && max in 10..200) {
            val fromStub = LinkedHashMap<Int, String>()
            for (code in 1..max) {
                val name = transactionName(code)
                if (name in handledMethods) fromStub[code] = name
            }
            if (fromStub.isNotEmpty()) return fromStub to "Stub.getDefaultTransactionName（1..$max）"
        }
        return knownCodes to "内置 code 表（API 35 实测）"
    }

    fun observedSummary(): String =
        observedCodes.entries.sortedByDescending { it.value }.take(12)
            .joinToString(" ") { "c${it.key}×${it.value}" }

    fun install(): Result {
        val mode = HiddenApi.status
        if (!mode.usable) return Result(false, "字段访问不可用：${mode.note}")

        val stub = HiddenApi.forName("android.accounts.IAccountManager\$Stub")
            ?: return Result(false, "找不到 IAccountManager\$Stub")

        val (resolved, source) = resolveCodes(stub)
        val codes = LinkedHashMap<Int, String>()
        resolved.forEach { (code, name) ->
            if (name in handledMethods) codes[code] = name
        }
        if (codes.isEmpty()) return Result(false, "未读到任何 transaction code")
        log("account: code 表来源=$source（${codes.size} 项）")

        val serviceManager = HiddenApi.forName("android.os.ServiceManager")
            ?: return Result(false, "找不到 ServiceManager")
        @Suppress("UNCHECKED_CAST")
        val cache = HiddenApi.getStaticObject(serviceManager, "sCache") as? MutableMap<String, Any>
            ?: return Result(false, "sCache 不可用（尚未初始化）")

        val real = realBinder(serviceManager)
        if (real == null) return Result(false, "拿不到真实 account 服务，无法透传")

        // 统一按方法名分发：不再"猜 code"（历史上 42 被当成 addAccount，
        // 实际是 registerAccountListener，导致 Play Store 的 token 请求永远没人应答）。
        val allHandlers = codes.mapValues { (code, name) ->
            { data: Parcel, reply: Parcel? ->
                try {
                    handle(code, name, data, reply)
                } catch (error: Exception) {
                    // Never forward a failed virtual-account mutation to host AMS.
                    // Clear partial output so callers receive a valid exception parcel.
                    log("account.$name failed=${error.javaClass.simpleName}")
                    reply?.setDataSize(0)
                    reply?.setDataPosition(0)
                    reply?.writeException(IllegalStateException("Container account operation failed: $name"))
                    true
                }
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
        context?.let { AccountChanges.install(it) }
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
    private fun handleAuthRequest(method: String, data: Parcel) {
        val call = parseCall(method, data)
        authRequests++
        if (authRequests <= 6) {
            log(
                "account: $method 参数 name=${call.accountName} type=${call.accountType} " +
                    "tokenType=${call.tokenType} 回调=${call.response != null}（第 ${authRequests} 次）",
            )
        }
        val type = call.accountType?.takeIf { it.isNotBlank() } ?: "com.google"
        val tokenType = call.tokenType.orEmpty()

        // 优先按调用方点名的账号找；没点名时退回该类型第一个。
        val accounts = store?.list().orEmpty()
        val account = accounts.firstOrNull {
            it.type == type && (call.accountName == null || it.name == call.accountName)
        } ?: accounts.firstOrNull { it.type == type }

        // tokenType 为空时（Play Store 在"还没拿到授权"阶段就是这么问的）优先给
        // googleplay 作用域的那个 token —— 容器里 microG 早就把它写好了，
        // 不给的话 Play Store 会以为要重新授权，把 microG 的同意页拉起来。
        val token = account?.let { acc ->
            store?.peekToken(acc, tokenType)
                ?: if (tokenType.isBlank()) {
                    store?.peekToken(acc, PLAY_SCOPE) ?: store?.singleToken(acc)?.second
                } else {
                    null
                }
        }

        val bundle = android.os.Bundle()
        // 过期检查：容器闲置几天后 token 会失效，这时必须走"重新授权"这条路，
        // 而不是把死 token 交出去 —— 交了 Play Store 只会显示
        // 「出了点问题 / 需要进行身份验证」，连重试都不会自己刷新。
        val expired = account != null && store?.isTokenExpired(account, tokenType) == true
        if (method == "getAuthToken" && account != null && tokenType.isNotBlank() &&
            (token.isNullOrBlank() || expired) && call.response != null && authenticator != null) {
            authenticator!!.token(account, tokenType, call.options) { result -> respond(call.response, result) }
            return
        }
        if (expired) {
            // 死 token 直接扔掉，别让它被下一次调用又捞出来
            token?.let { store?.invalidateToken(type, it) }
            log("account: $method($tokenType) → token 已过期，转为重新授权")
        }
        if (account != null && !token.isNullOrBlank() && !expired) {
            bundle.putString(android.accounts.AccountManager.KEY_ACCOUNT_NAME, account.name)
            bundle.putString(android.accounts.AccountManager.KEY_ACCOUNT_TYPE, account.type)
            bundle.putString(android.accounts.AccountManager.KEY_AUTHTOKEN, token)
            log("account: $method($tokenType) → 容器账号 ${account.name} 的已有 token")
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
                "account: $method(tokenType='$tokenType') → 回 KEY_INTENT" +
                    "（账号=${account?.name ?: "无"}）",
            )
        }

        if (call.response != null) {
            respond(call.response, bundle)
        } else {
            // 拿不到回调通道（签名变化）：退回"自己拉起登录页"
            launchMicrogLogin(listOf(type, tokenType))
        }
    }

    /** 一次账号调用的解析结果（只保留应答需要的字段）。 */
    private class AccountCall(
        val response: IBinder?,
        val accountName: String? = null,
        val accountType: String? = null,
        val tokenType: String? = null,
        val features: List<String> = emptyList(),
        val options: android.os.Bundle = android.os.Bundle(),
    )

    /**
     * 按 AIDL 契约解析参数。
     *
     * 方法签名取自设备 framework.jar 的 `method_ids`（`tools/dump_iface_methods.py`）：
     * 所有回调式方法都是 **`IAccountManagerResponse` 打头**，其余参数依次跟在后面。
     *
     * 关键点：不能用 `Parcel.marshall()` 之类的字节级手段 —— 装着 binder 的 parcel
     * 不允许 marshal（会抛 IllegalStateException），只能顺序读。
     */
    private fun parseCall(method: String, data: Parcel): AccountCall {
        if (!skipInterfaceToken(data)) return AccountCall(scanFirstBinder(data))
        return runCatching {
            val response = runCatching { data.readStrongBinder() }.getOrNull()
            when (method) {
                "getAuthToken" -> {
                    val account = readAccount(data)
                    val tokenType = runCatching { data.readString() }.getOrNull()
                    data.readInt() // notifyOnAuthFailure
                    data.readInt() // expectActivityLaunch
                    val options = data.readTypedObject(android.os.Bundle.CREATOR) ?: android.os.Bundle()
                    options.putInt("callerUid", android.os.Binder.getCallingUid())
                    options.putInt("callerPid", android.os.Binder.getCallingPid())
                    // Local Binder interception can retain the identity of an
                    // unrelated outer transaction. Resolve the requested guest
                    // through the container registry instead of forwarding it.
                    val runtimePackage = com.tony.opengbox.core.engine.client.GuestAppRuntime.processOwner
                        ?: com.tony.opengbox.core.engine.spoof.SpoofRuntime.currentPackage()
                    val callerPackage = if (options.getString("androidPackageName") == context?.packageName) {
                        runtimePackage.also { options.putString("androidPackageName", it) }
                    } else options.getString("androidPackageName")
                    val caller = context?.let {
                        com.tony.opengbox.core.ContainerEngine.get(it).registry.find(callerPackage.orEmpty())
                    }
                    if (caller != null) {
                        options.putInt("callerUid", caller.virtualUid)
                        options.putInt("callerPid", 0)
                    }
                    AccountCall(response, account?.first, account?.second, tokenType, options = options)
                }

                "addAccount", "startAddAccountSession" -> {
                    val accountType = runCatching { data.readString() }.getOrNull()
                    val tokenType = runCatching { data.readString() }.getOrNull()
                    AccountCall(response, null, accountType, tokenType)
                }

                "startUpdateCredentialsSession", "updateCredentials" -> {
                    val account = readAccount(data)
                    val tokenType = runCatching { data.readString() }.getOrNull()
                    AccountCall(response, account?.first, account?.second, tokenType)
                }

                "hasFeatures" -> {
                    val account = readAccount(data)
                    val features = runCatching { data.createStringArray() }.getOrNull()
                    AccountCall(
                        response,
                        account?.first,
                        account?.second,
                        features = features?.toList().orEmpty(),
                    )
                }

                "getAccountsByFeatures", "getAccountByTypeAndFeatures" -> {
                    val accountType = runCatching { data.readString() }.getOrNull()
                    val features = runCatching { data.createStringArray() }.getOrNull()
                    AccountCall(
                        response,
                        accountType = accountType,
                        features = features?.toList().orEmpty(),
                    )
                }

                "getAuthTokenLabel" -> {
                    val accountType = runCatching { data.readString() }.getOrNull()
                    val tokenType = runCatching { data.readString() }.getOrNull()
                    AccountCall(response, accountType = accountType, tokenType = tokenType)
                }

                else -> AccountCall(response)
            }
        }.getOrElse { AccountCall(response = scanFirstBinder(data)) }
    }

    /**
     * 读掉 AIDL 的 interface token（用公开的 `Parcel.enforceInterface`，它自己认布局）。
     *
     * @return 是否是本接口（描述符对不上时抛异常，返回 false）
     */
    private fun skipInterfaceToken(data: Parcel): Boolean = runCatching {
        data.setDataPosition(0)
        data.enforceInterface(DESCRIPTOR)
        true
    }.getOrElse {
        runCatching {
            data.setDataPosition(4)
            data.enforceInterface(DESCRIPTOR)
            true
        }.getOrDefault(false)
    }

    /** 描述符对不上时的兜底：扫字找第一个 strong binder（`-1` 标记 + handle）。 */
    private fun scanFirstBinder(data: Parcel): IBinder? = runCatching {
        val size = data.dataSize()
        var pos = 0
        while (pos + 8 <= size) {
            data.setDataPosition(pos)
            val mark = runCatching { data.readInt() }.getOrNull() ?: return null
            if (mark == -1) {
                data.setDataPosition(pos)
                runCatching { data.readStrongBinder() }.getOrNull()?.let { return it }
            }
            pos += 4
        }
        null
    }.getOrNull()

    /** 读一个可空的 `Account`（先 presence int，再 name/type 两个字符串）。 */
    private fun readAccount(data: Parcel): Pair<String, String>? = runCatching {
        data.readTypedObject(Account.CREATOR)?.let { it.name to it.type }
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
        // 回调式方法：结果走 `onResult(Bundle)`，transaction 本身只回一个空异常头。
        if (method in callbackMethods) {
            when (method) {
                "getAuthToken", "addAccount", "startAddAccountSession",
                "startUpdateCredentialsSession", "updateCredentials",
                -> {
                    // 「添加账号 / 取 token」：系统侧没有 com.google 的 authenticator。
                    // 正确做法是像真的 authenticator 一样**通过 response 回调**回包：
                    // - 容器里有账号且该 token 类型已有值 → 直接把 token 交给调用方；
                    // - 否则回 `KEY_INTENT`（容器里的 microG 登录页），由调用方自己拉起来。
                    handleAuthRequest(method, data)
                }

                "hasFeatures" -> handleHasFeatures(data)
                "getAccountsByFeatures" -> handleAccountsByFeatures(data)
                "getAccountByTypeAndFeatures" -> handleAccountByTypeAndFeatures(data)
                "getAuthTokenLabel" -> handleAuthTokenLabel(data)
                "removeAccountAsUser" -> {
                    check(skipInterfaceToken(data))
                    val response = data.readStrongBinder()
                    val account = data.readTypedObject(Account.CREATOR)
                    val removed = account != null && store?.remove(account) == true
                    response?.let {
                        respond(it, android.os.Bundle().apply {
                            putBoolean(android.accounts.AccountManager.KEY_BOOLEAN_RESULT, removed)
                        })
                    }
                }
            }
            reply.writeNoException()
            return true
        }

        // Decode typed objects using their CREATOR. Scanning strings discards nulls
        // and mistakes Account.accessId for a password/token type on recent Android.
        val writeMethods = setOf(
            "addAccountExplicitly", "addAccountExplicitlyWithVisibility",
            "removeAccountExplicitly", "setPassword", "getPassword", "clearPassword",
            "setAuthToken", "peekAuthToken", "setUserData", "getUserData", "getUserDataWithUser",
        )
        if (method in writeMethods) return handleAccountData(method, data, reply)
        val args = stringArgs(data)
        val account = accountOf(args)
        return when (method) {
            "setAccountVisibility", "getAccountVisibility" -> {
                // These accounts belong to the container, never the host AMS.
                // microG calls setAccountVisibility after obtaining its GMS token.
                check(skipInterfaceToken(data)) { "Invalid account interface token" }
                val pair = readAccount(data)
                val target = pair?.let { Account(it.first, it.second) }
                val packageName = data.readString()
                val key = "opengbox.visibility.$packageName"
                reply.writeNoException()
                if (method == "setAccountVisibility") {
                    val visibility = data.readInt()
                    val exists = target != null && store?.exists(target) == true
                    if (exists) store?.setUserData(target!!, key, visibility.toString())
                    reply.writeInt(if (exists) 1 else 0)
                } else {
                    val visibility = target?.let { store?.userData(it, key)?.toIntOrNull() } ?: 0
                    reply.writeInt(visibility)
                }
                true
            }

            "registerAccountListener", "unregisterAccountListener", "updateAppPermission" -> {
                // 系统侧 AccountManagerService 只认它自己认得的账号类型，转发过去必然抛
                // SecurityException（Play Store 一启动就会注册监听），这里当作"已登记"。
                reply.writeNoException()
                log("account.$method → 空实现")
                true
            }

            "invalidateAuthToken" -> {
                val type = args.getOrNull(0)
                val token = args.getOrNull(1)
                if (type != null && token != null) store?.invalidateToken(type, token)
                reply.writeNoException()
                log("account.invalidateAuthToken type=$type")
                true
            }

            "getAuthenticatorTypes" -> {
                reply.writeNoException()
                reply.writeTypedArray(authenticatorTypes(), 0)
                log("account.getAuthenticatorTypes → ${authenticatorTypes().size} 个")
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

    /** Exact IAccountManager data contract, also exercised with real device Parcels. */
    internal fun handleAccountData(method: String, data: Parcel, reply: Parcel): Boolean {
        check(skipInterfaceToken(data)) { "Invalid account interface token" }
        val account = requireNotNull(data.readTypedObject(Account.CREATOR)) { "Missing account" }
        when (method) {
            "addAccountExplicitly", "addAccountExplicitlyWithVisibility" -> {
                val password = data.readString()
                val extras = data.readTypedObject(android.os.Bundle.CREATOR)
                val visibility = if (method == "addAccountExplicitlyWithVisibility") {
                    data.readHashMap(javaClass.classLoader)
                } else null
                val added = store?.add(account, password, extras) == true
                if (added) visibility?.forEach { (pkg, value) ->
                    if (pkg is String && value is Int) {
                        store?.setUserData(account, "opengbox.visibility.$pkg", value.toString())
                    }
                }
                reply.writeNoException()
                reply.writeInt(if (added) 1 else 0)
                log("account.$method result=$added reason=${if (added) "created" else "duplicate-or-store-unavailable"}")
            }
            "removeAccountExplicitly" -> {
                val removed = store?.remove(account) == true
                reply.writeNoException()
                reply.writeInt(if (removed) 1 else 0)
            }
            "getPassword", "peekAuthToken", "getUserData", "getUserDataWithUser" -> {
                val value = when (method) {
                    "getPassword" -> store?.password(account)
                    "peekAuthToken" -> data.readString()?.let { store?.peekToken(account, it) }
                    else -> data.readString()?.let { store?.userData(account, it) }
                }
                reply.writeNoException()
                reply.writeString(value)
            }
            else -> {
                when (method) {
                    "setPassword" -> store?.setPassword(account, data.readString())
                    "clearPassword" -> store?.setPassword(account, null)
                    "setAuthToken" -> {
                        val type = requireNotNull(data.readString())
                        store?.setToken(account, type, data.readString())
                    }
                    "setUserData" -> {
                        val key = requireNotNull(data.readString())
                        store?.setUserData(account, key, data.readString())
                    }
                }
                reply.writeNoException()
            }
        }
        return true
    }

    /** `hasFeatures`：Play Store 用它判断"这个账号能不能用于商店"（如 `service_googleplay`）。 */
    private fun handleHasFeatures(data: Parcel) {
        val call = parseCall("hasFeatures", data)
        val ok = store?.list().orEmpty().any { it.type == (call.accountType ?: "com.google") }
        val bundle = android.os.Bundle().apply {
            putBoolean(android.accounts.AccountManager.KEY_BOOLEAN_RESULT, ok)
        }
        call.response?.let { respond(it, bundle) }
        log("account.hasFeatures features=${call.features} → $ok")
    }

    /** `getAccountsByFeatures`：回调 `KEY_ACCOUNTS`（Account[]）。 */
    private fun handleAccountsByFeatures(data: Parcel) {
        val call = parseCall("getAccountsByFeatures", data)
        val type = call.accountType ?: "com.google"
        val accounts = store?.list().orEmpty().filter { it.type == type }
        val bundle = android.os.Bundle().apply {
            putParcelableArray(
                android.accounts.AccountManager.KEY_ACCOUNTS,
                accounts.toTypedArray(),
            )
        }
        call.response?.let { respond(it, bundle) }
        log("account.getAccountsByFeatures type=$type → ${accounts.size} 个")
    }

    /** `getAccountByTypeAndFeatures`：回调单个账号（没有就回空 Bundle）。 */
    private fun handleAccountByTypeAndFeatures(data: Parcel) {
        val call = parseCall("getAccountByTypeAndFeatures", data)
        val type = call.accountType ?: "com.google"
        val account = store?.list().orEmpty().firstOrNull { it.type == type }
        val bundle = android.os.Bundle().apply {
            account?.let {
                putString(android.accounts.AccountManager.KEY_ACCOUNT_NAME, it.name)
                putString(android.accounts.AccountManager.KEY_ACCOUNT_TYPE, it.type)
            }
        }
        call.response?.let { respond(it, bundle) }
        log("account.getAccountByTypeAndFeatures type=$type → ${account?.name ?: "无"}")
    }

    /** `getAuthTokenLabel`：回调 `KEY_AUTHTOKEN_LABEL`（这个键是 @hide，只能写字面量）。 */
    private fun handleAuthTokenLabel(data: Parcel) {
        val call = parseCall("getAuthTokenLabel", data)
        val bundle = android.os.Bundle().apply { putString("authTokenLabelKey", "Google") }
        call.response?.let { respond(it, bundle) }
        log("account.getAuthTokenLabel type=${call.accountType} token=${call.tokenType}")
    }

    /**
     * `getAuthenticatorTypes`：系统据此知道"哪种账号类型由哪个包提供"。
     * 容器里 com.google 由 microG 提供，如实回一条；构造失败就回空数组（不影响主链路）。
     */
    private fun authenticatorTypes(): Array<android.accounts.AuthenticatorDescription> = runCatching {
        val ctor = android.accounts.AuthenticatorDescription::class.java.getDeclaredConstructor(
            String::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        arrayOf(
            ctor.newInstance("com.google", MICROG_PACKAGE, 0, 0, 0, 0, true)
                as android.accounts.AuthenticatorDescription,
        )
    }.getOrDefault(emptyArray())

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

        /** Play Store 唯一的那个作用域；容器里 microG 登录完成后会把它写进账号表。 */
        const val PLAY_SCOPE = "oauth2:https://www.googleapis.com/auth/googleplay"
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
