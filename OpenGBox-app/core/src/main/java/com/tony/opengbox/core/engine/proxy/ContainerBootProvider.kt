package com.tony.opengbox.core.engine.proxy

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.logger.Logger

/**
 * 进程启动引导（对应 GBox 由 SDK 内部 Provider 自动初始化的方式）。
 *
 * 为什么用 ContentProvider 而不是 Application：
 * 1. GBox 的 SDK 就是这样自动初始化的（manifest 里声明 Provider，进程一起来就 `onCreate`）；
 * 2. 我们不需要为宿主写 Application 子类，容器层自成一体；
 * 3. `onCreate` 早于任何 Activity，Hook 能在页面打开前就位。
 *
 * 现在只做**零语义风险**的部分：系统服务观察层（package/user/location/telephony）。
 * AM/账号/通知等语义 Hook 仍由容器页启动或设置页手动触发。
 */
class ContainerBootProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        val ctx = context ?: return true
        runCatching {
            val engine = ContainerEngine.get(ctx)
            val result = engine.installObserveTaps()
            Logger.i("boot: ${result.note}")
        }.onFailure {
            Logger.w("boot provider 初始化失败：${it.javaClass.simpleName}: ${it.message}")
        }
        return true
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
