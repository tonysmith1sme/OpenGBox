package com.tony.opengbox.core.engine.gms.proxy

import android.content.Context
import android.os.Process
import com.tony.opengbox.core.engine.model.InstalledApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 完整性校验兼容层门面：扫描 + 策略 + 远程代签 + 身份自洽。
 *
 * 与容器运行时的接口（M3/M4 接入 Binder Hook 后生效）：
 * - `IntegrityService` / `ExpressIntegrityService` / GMS broker 的绑定请求被容器截获；
 * - 按当前策略处理：
 *   - PASSTHROUGH → 容器做中间人转发给真实服务（可附带身份改写），或完全不接管
 *   - REMOTE_ATTEST → 调 [RemoteAttestClient] 取真 token 后回填
 *   - LOCAL_SHIM → 回填合成 token（仅测试）
 */
class IntegrityManager(context: Context) {

    private val appContext = context.applicationContext
    val settings = IntegritySettings(appContext)
    private val scanner = IntegrityScanner()
    private val remote = RemoteAttestClient(settings)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val cache = mutableMapOf<String, IntegrityReport>()

    suspend fun scan(app: InstalledApp, force: Boolean = false): IntegrityReport =
        withContext(Dispatchers.IO) {
            if (!force) cache[app.packageName]?.let { return@withContext it }
            val report = scanner.scan(app.packageName, app.apkPath)
            cache[app.packageName] = report
            report
        }

    /** 供未来的 Binder Hook 调用：按当前策略取一个 token。 */
    suspend fun acquireToken(packageName: String, nonce: String, api: String): RemoteAttestClient.Result {
        return when (settings.strategy) {
            IntegrityStrategy.PASSTHROUGH ->
                RemoteAttestClient.Result(false, null, "直通模式：由 GMS 处理")

            IntegrityStrategy.REMOTE_ATTEST -> remote.requestToken(packageName, nonce, api)

            IntegrityStrategy.LOCAL_SHIM ->
                RemoteAttestClient.Result(
                    true,
                    "opengbox-local-shim:" + android.util.Base64.encodeToString(
                        "$packageName:$nonce".toByteArray(),
                        android.util.Base64.NO_WRAP,
                    ),
                    "本地桩 token（仅测试，不保证通过服务端验签）",
                )
        }
    }

    /** 非挂起版本：给 Binder 线程用（回包必须异步，不能阻塞 transaction）。 */
    fun acquireTokenAsync(
        packageName: String,
        nonce: String,
        api: String,
        onResult: (RemoteAttestClient.Result) -> Unit,
    ) {
        scope.launch {
            val result = runCatching { acquireToken(packageName, nonce, api) }
                .getOrElse { RemoteAttestClient.Result(false, null, "${it.javaClass.simpleName}: ${it.message}") }
            withContext(Dispatchers.Main.immediate) { onResult(result) }
        }
    }

    fun invalidate(packageName: String) {
        cache.remove(packageName)
    }

    // ---------------------------------------------------------------- 身份

    /**
     * 出站改写规则：把 guest 自述的身份换成内核实际盖章的身份。
     *
     * - `virtualUid → Process.myUid()`：容器给 guest 分配的 uid 一旦出现在请求体里，
     *   和真实 `getCallingUid()` 必然不等，需要拉平；
     * - `guestPackage → hostPackage`：**仅等长时**才改（否则会破坏 parcel 布局）。
     */
    fun rewriteRulesFor(guestPackage: String): RewriteRules {
        if (!settings.rewriteIdentity) return RewriteRules.NONE
        val hostUid = Process.myUid()
        val app = runCatching {
            com.tony.opengbox.core.ContainerEngine.get(appContext).registry.find(guestPackage)
        }.getOrNull()

        val intRules = if (app != null && app.virtualUid != hostUid) {
            mapOf(app.virtualUid to hostUid)
        } else {
            emptyMap()
        }
        val hostPackage = appContext.packageName
        val stringRules = if (guestPackage != hostPackage && guestPackage.length == hostPackage.length) {
            mapOf(guestPackage to hostPackage)
        } else {
            emptyMap()
        }
        return RewriteRules(intRules, stringRules)
    }

    /** 容器内视图用的 guest 身份（`uid<<32|pid`）。 */
    fun guestIdentityFor(guestPackage: String): BinderIdentity {
        val app = runCatching {
            com.tony.opengbox.core.ContainerEngine.get(appContext).registry.find(guestPackage)
        }.getOrNull()
        return BinderIdentity.of(app?.virtualUid ?: Process.myUid(), Process.myPid())
    }
}
