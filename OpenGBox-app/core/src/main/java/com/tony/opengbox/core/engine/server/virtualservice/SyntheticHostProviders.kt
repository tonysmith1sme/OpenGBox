package com.tony.opengbox.core.engine.server.virtualservice

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * **宿主合成的 ContentProvider**：容器自己实现、不属于任何 guest APK 的那几个 authority。
 *
 * 目前只有一个：`com.gbox.android.check_env`（以及 `com.easy.abroad.check_env`）。
 *
 * 为什么需要它（逆向依据见 docs/43）：
 *
 * GBox 改过的 microG 里有一个上游没有的类 `com.google.android.gms.common.utils.AppEnv`，
 * 它在 `init(env, context)` 里做：
 *
 * ```
 * if (isGbox()) checkContentResult(context)
 *
 * checkContentResult:
 *   res = ContentResolver.call(
 *       Uri.parse("content://com.gbox.android.check_env"),
 *       "check_env", null,
 *       Bundle { "who" -> "com.google.android.gms" })
 *   platform     = res.getString("platform")
 *   package_name = res.getString("package_name")
 *   channel      = res.getString("channel")
 * ```
 *
 * 拿不到就 `Log.w("AppEnv", "check env failed.")`。
 *
 * 我们容器里没有这个 provider，于是每次启动都打这条日志（实测确认），
 * 而且 GBox 的 `ReportEvent` / DroidGuard 云机化分支都依赖 `AppEnv.getHostAppPackageName()`，
 * 它返回的是 `com.gbox.android` / `com.easy.abroad`。补上这个 provider 之后，
 * `CHANNEL` 与平台信息就和真机 GBox 一致了。
 */
object SyntheticHostProviders {

    /** `com.gbox.android.check_env` / `com.easy.abroad.check_env` 的权威后缀。 */
    private const val CHECK_ENV_SUFFIX = ".check_env"

    /** 宿主包名 → 我们冒充的平台标识。 */
    private const val PLATFORM = "android"

    fun ensure(authority: String, hostContext: Context, log: (String) -> Unit): Boolean {
        if (!authority.endsWith(CHECK_ENV_SUFFIX)) return false
        val hostPackage = authority.removeSuffix(CHECK_ENV_SUFFIX)
        val info = ProviderInfo().apply {
            this.authority = authority
            name = CheckEnvProvider::class.java.name
            packageName = hostPackage
            exported = true
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = hostPackage
            }
        }
        GuestProviderRegistry.register(info) {
            CheckEnvProvider(hostPackage).also { p ->
                runCatching { p.attachInfo(hostContext, info) }
            }
        }
        log("跨应用 provider：$authority 由容器合成（宿主 $hostPackage 的环境反查）")
        return runCatching { GuestProviderRegistry.warmUp(authority).isSuccess }
            .getOrDefault(false)
    }

    /**
     * `content://<host>.check_env` 的应答。
     *
     * 只实现 `call("check_env")`，其余方法一律返回 null / 0 —— microG 只走 call。
     */
    class CheckEnvProvider(private val hostPackage: String) : ContentProvider() {

        override fun onCreate(): Boolean = true

        override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
            if (method != "check_env") return null
            return Bundle().apply {
                putString("platform", PLATFORM)
                putString("package_name", hostPackage)
                // GBox 用 channel 区分分发渠道；给空串等价于"官方渠道"
                putString("channel", "")
                // 一些版本还会读 who，原样回显便于对端校验
                extras?.getString("who")?.let { putString("who", it) }
            }
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
