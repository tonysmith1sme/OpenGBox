package com.tony.opengbox.core.engine.server.virtualservice

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.provider.Settings

/**
 * 容器的**系统 Settings 替身**。
 *
 * 为什么需要它（实测依据）：guest 跑在宿主进程里，`Settings.Global/Secure/System`
 * 的读写最终是 `ContentResolver.call("settings", method, ...)` → 系统 SettingsProvider。
 * 那边按**宿主真实 uid** 做权限检查，写操作要求 `WRITE_SECURE_SETTINGS`，
 * 宿主没有就抛：
 *
 * ```
 * SecurityException: Permission denial, must have one of:
 *   [android.permission.WRITE_SECURE_SETTINGS]
 *   at SettingsProvider.enforceHasAtLeastOnePermission(SettingsProvider.java:2435)
 *   at SettingsProvider.mutateGlobalSetting(SettingsProvider.java:1547)
 *   at SettingsProvider.insertGlobalSetting(SettingsProvider.java:1501)
 *   at SettingsProvider.call(SettingsProvider.java:469)
 * ```
 *
 * Play Store 每轮启动约 60 秒后撞上这条（`VerifyApps: Error occurred while updating
 * consent`），之后彻底静默、不再发任何网络请求。真机上它有这个权限，写一定成功。
 *
 * 做法：
 * - 写类 `call`（insertGlobalSetting / mutateGlobalSetting / …）→ 记进容器自己的
 *   SharedPreferences，回成功；
 * - 读类 `call` 与 `query` → 先查容器存储，没有就**转发给系统**（读不需要写权限）。
 *
 * 值只存在容器里，不污染宿主。
 */
class ContainerSettingsProvider : ContentProvider() {

    private lateinit var overlay: android.content.SharedPreferences

    override fun onCreate(): Boolean {
        val ctx = context ?: return false
        overlay = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        // 写类方法：吞掉并记进容器存储
        if (isWrite(method)) {
            val key = extras?.getString("key") ?: arg
            val value = extras?.get("value")
            if (key != null) {
                runCatching {
                    val e = overlay.edit()
                    when (value) {
                        null -> e.remove(key)
                        is Int -> e.putInt(key, value)
                        is Long -> e.putLong(key, value)
                        is Float -> e.putFloat(key, value)
                        is Boolean -> e.putBoolean(key, value)
                        else -> e.putString(key, value.toString())
                    }
                    e.apply()
                }
            }
            return Bundle.EMPTY
        }
        // 读类方法：先查容器，没有再转发给系统
        val key = arg ?: extras?.getString("key")
        if (key != null) {
            val v = runCatching { overlay.all[key] }.getOrNull()
                ?: when (key) {
                    "device_provisioned", "user_setup_complete" -> "1"
                    else -> null
                }
            if (v != null) {
                return Bundle().apply {
                    // Settings.NameValueCache reads value with getString even
                    // when the public caller requested getInt/getLong.
                    putString("value", v.toString())
                }
            }
        }
        return runCatching { super.call(method, arg, extras) }.getOrNull()
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        // 系统会带 "name" 列来查单个键；能查到容器值就自己应答
        val name = selectionArgs?.firstOrNull() ?: uri.lastPathSegment
        if (name != null) {
            val v = runCatching { overlay.all[name] }.getOrNull()
                ?: when (name) {
                    "device_provisioned", "user_setup_complete" -> "1"
                    else -> null
                }
            if (v != null) {
                return MatrixCursor(arrayOf("value")).apply { addRow(arrayOf(v)) }
            }
        }
        // 容器值没有命中就不自己应答（返回 null 让框架继续用系统 provider）
        return null
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        values?.valueSet()?.forEach { (k, v) ->
            runCatching {
                val e = overlay.edit()
                when (v) {
                    is Int -> e.putInt(k, v)
                    is Long -> e.putLong(k, v)
                    is Float -> e.putFloat(k, v)
                    is Boolean -> e.putBoolean(k, v)
                    else -> e.putString(k, v.toString())
                }
                e.apply()
            }
        }
        return uri
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        selectionArgs?.firstOrNull()?.let { k ->
            runCatching { overlay.edit().remove(k).apply() }
        }
        return 1
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        insert(uri, values)
        return 1
    }

    private fun isWrite(method: String): Boolean {
        val m = method.lowercase()
        return m.startsWith("insert") || m.startsWith("mutate") || m.startsWith("put") ||
            m.startsWith("set") || m.startsWith("delete") || m.startsWith("reset")
    }

    companion object {
        private const val PREFS = "container_settings_overlay"

        /** authority → 我们合成的 provider 实例（单例）。 */
        private var instance: ContainerSettingsProvider? = null

        fun provider(context: Context): ContainerSettingsProvider {
            instance?.let { return it }
            val p = ContainerSettingsProvider()
            val info = android.content.pm.ProviderInfo().apply {
                authority = Settings.AUTHORITY
                name = ContainerSettingsProvider::class.java.name
                packageName = context.packageName
                exported = false
                // `ActivityThread.installProviderAuthoritiesLocked` 会读 `info.applicationInfo.uid`，
                // 这里是 null 就是 `NullPointerException: Attempt to read from field 'int
                // android.content.pm.ApplicationInfo.uid' on a null object reference`
                // —— Play Store 的 Settings.NameValueCache 一读系统设置就崩在这。
                applicationInfo = context.applicationInfo
            }
            runCatching { p.attachInfo(context, info) }
                .onFailure { p.contextFallback(context) }
            instance = p
            return p
        }

        /** 构造 `ContentProviderHolder` 给 `IActivityManager.getContentProvider` 直接返回。 */
        fun holder(context: Context): Any? = runCatching {
            val p = provider(context)
            val getIcp = ContentProvider::class.java.getDeclaredMethod("getIContentProvider")
            getIcp.isAccessible = true
            val icp = getIcp.invoke(p) ?: return null

            val holderCls = Class.forName("android.app.ContentProviderHolder")
            val info = android.content.pm.ProviderInfo().apply {
                authority = Settings.AUTHORITY
                name = ContainerSettingsProvider::class.java.name
                packageName = context.packageName
                exported = false
                // 同上：holder 里的 ProviderInfo 也必须带 applicationInfo，否则
                // acquireProvider → installProvider 会 NPE
                applicationInfo = context.applicationInfo
            }
            val holder = holderCls.getDeclaredConstructor(android.content.pm.ProviderInfo::class.java)
                .newInstance(info)
            holderCls.declaredFields.firstOrNull { it.name == "provider" }?.let {
                it.isAccessible = true
                it.set(holder, icp)
            }
            holderCls.declaredFields.firstOrNull { it.name == "noReleaseNeeded" }?.let {
                it.isAccessible = true
                it.setBoolean(holder, true)
            }
            holder
        }.getOrNull()
    }
}

/** attachInfo 失败时的兜底（极少数 ROM 上 ProviderInfo 校验更严）。 */
internal fun ContainerSettingsProvider.contextFallback(context: Context) {
    runCatching {
        val f = ContentProvider::class.java.getDeclaredField("mContext")
        f.isAccessible = true
        f.set(this, context)
        val onCreate = ContentProvider::class.java.getDeclaredMethod("onCreate")
        onCreate.isAccessible = true
        onCreate.invoke(this)
    }
}
