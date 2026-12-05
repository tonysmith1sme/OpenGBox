package com.tony.opengbox.core.engine.server.virtualservice

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor

/**
 * 宿主清单里注册的**中继 provider**：把系统对某些 authority 的查询转给容器内的 guest provider。
 *
 * 为什么要这么绕：Play Store 取 GMS 配置时，系统先要确认"这个 authority 存在"，
 * 由 `ActivityManagerService.checkContentProviderAccess`（services.jar）判定；
 * 容器里的 authority 系统不认识，于是直接抛
 * `SecurityException: Failed to find provider … expected to find a valid ContentProvider`。
 * 这条路径**不经过** ContentResolver，也不经过我们进程内的 AMS 代理
 * （实测 AMS 方法直方图里根本没有这次调用）。
 *
 * 解法：把 guest 启动必需的 authority **声明在宿主 manifest 里**，系统就认识它们；
 * 数据仍由容器里的 guest provider 提供，这几个类只做转发。
 *
 * 代价：与真机上的 GMS 冲突，只能装在"没有 GMS 的设备"上 —— 正是本项目的目标设备。
 */
abstract class RelayProvider(private val authority: String) : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun delegate(): ContentProvider? {
        val ctx = context ?: return null
        return runCatching {
            CrossAppProviderBootstrap.ensureProvider(authority, ctx) { line ->
                com.tony.opengbox.core.engine.logger.Logger.i("relay: $line")
            }
        }.getOrNull()
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? =
        delegate()?.call(method, arg, extras)

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = delegate()?.query(uri, projection, selection, selectionArgs, sortOrder)

    override fun getType(uri: Uri): String? = delegate()?.getType(uri)

    override fun insert(uri: Uri, values: ContentValues?): Uri? = delegate()?.insert(uri, values)

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        delegate()?.delete(uri, selection, selectionArgs) ?: 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = delegate()?.update(uri, values, selection, selectionArgs) ?: 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
        delegate()?.openFile(uri, mode)
}

/** GServices（Play Store 读配置的最主要入口）。 */
class GservicesRelay : RelayProvider("com.google.android.gsf.gservices")

/** Phenotype（实验开关）。 */
class PhenotypeRelay : RelayProvider("com.google.android.gms.phenotype")

/** GMS 的组件发现入口。 */
class ChimeraRelay : RelayProvider("com.google.android.gms.chimera")
