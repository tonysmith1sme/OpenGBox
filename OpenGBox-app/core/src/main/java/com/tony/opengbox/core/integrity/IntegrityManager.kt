package com.tony.opengbox.core.integrity

import android.content.Context
import com.tony.opengbox.core.model.InstalledApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 完整性校验兼容层门面：扫描 + 策略 + 远程代签。
 *
 * 与容器运行时的接口（M3/M4 接入 Binder Hook 后生效）：
 * - `IntegrityService` / `ExpressIntegrityService` 的绑定请求被容器截获；
 * - 按当前策略处理：
 *   - PASSTHROUGH → 交给真实 GMS（若宿主有）
 *   - REMOTE_ATTEST → 调 [RemoteAttestClient] 取真 token 后回填
 *   - LOCAL_SHIM → 回填合成 token（仅测试）
 */
class IntegrityManager(context: Context) {

    private val appContext = context.applicationContext
    val settings = IntegritySettings(appContext)
    private val scanner = IntegrityScanner()
    private val remote = RemoteAttestClient(settings)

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

    fun invalidate(packageName: String) {
        cache.remove(packageName)
    }
}
