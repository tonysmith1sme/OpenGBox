package com.tony.opengbox.core.engine.systemservice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File
import com.tony.opengbox.core.engine.proxy.*

/**
 * 桌面快捷方式。
 *
 * 容器里的应用并不在系统 PackageManager 里，所以系统不会自动为它生成图标；
 * 需要我们自己"发布一个快捷方式"，点击后用 Intent 打开对应实例的容器页。
 *
 * 用 `ShortcutManagerCompat.requestPinShortcut`（API 26+，部分桌面需要用户确认）。
 * 图标从容器里保存的 `icon.png` 读成位图（不依赖 FileProvider，避免授权问题）。
 */
class ShortcutPublisher(private val context: Context) {

    data class Result(val ok: Boolean, val note: String)

    fun shortcutId(app: InstalledApp): String = "opengbox://${app.processKey}"

    fun publish(app: InstalledApp): Result {
        val launched = app.launchComponent
            ?: return Result(false, "该应用没有可启动的 Activity")

        val index = com.tony.opengbox.core.ContainerEngine.get(context).processSlots.assignExclusive(
            app.processKey, SlotProcesses.indexForInstance(app.instanceId),
        ) ?: return Result(false, "没有空闲的独立进程槽位")
        val page = SlotProcesses.componentForIndex(context.packageName, index)
        val intent = Intent().apply {
            component = page
            action = Intent.ACTION_MAIN
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(ProxyActivity.EXTRA_PACKAGE, app.packageName)
            putExtra(ProxyActivity.EXTRA_COMPONENT,
                ComponentName.unflattenFromString(launched)?.flattenToString() ?: launched)
            putExtra(ProxyActivity.EXTRA_LABEL, app.label)
            putExtra(ProxyActivity.EXTRA_SLOT, index)
            putExtra(ProxyActivity.EXTRA_INSTANCE, app.instanceId)
            putExtra(PendingIntentRoute.KEY_USER, app.userId)
            putExtra(PendingIntentRoute.KEY_INSTALLATION, app.installationId)
        }

        val shortcut = ShortcutInfoCompat.Builder(context, shortcutId(app))
            .setShortLabel(app.displayLabel)
            .setLongLabel(app.displayLabel)
            .setIntent(intent)
            .apply { iconOf(app)?.let { setIcon(it) } }
            .build()

        return runCatching {
            // 先尝试"钉到桌面"（需要桌面支持，多数国产桌面支持）
            val supported = ShortcutManagerCompat.isRequestPinShortcutSupported(context)
            if (!supported) {
                // 退化：设为动态快捷方式（长按宿主图标可见）
                ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
                return Result(true, "已添加到长按菜单（桌面不支持固定快捷方式）")
            }
            val ok = ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
            if (ok) Result(true, "已请求添加到桌面") else {
                ShortcutManagerCompat.pushDynamicShortcut(context, shortcut)
                Result(true, "桌面未响应，已添加到长按菜单")
            }
        }.getOrElse { t ->
            Result(false, "添加失败：${t.javaClass.simpleName}: ${t.message}")
        }
    }

    fun remove(app: InstalledApp): Boolean = runCatching {
        ShortcutManagerCompat.removeLongLivedShortcuts(context, listOf(shortcutId(app)))
        true
    }.getOrDefault(false)

    fun listIds(): List<String> = runCatching {
        ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_DYNAMIC)
            .map { it.id }
    }.getOrDefault(emptyList())

    private fun iconOf(app: InstalledApp): IconCompat? {
        val path = app.iconPath ?: return null
        val file = File(path)
        if (!file.isFile) return null
        val bitmap = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() ?: return null
        return IconCompat.createWithBitmap(bitmap)
    }
}

/** 供 UI 用的静态门面（避免到处 new）。 */
object Shortcuts {
    fun publish(context: Context, app: InstalledApp): ShortcutPublisher.Result =
        ShortcutPublisher(context.applicationContext).publish(app)

    fun remove(context: Context, app: InstalledApp): Boolean =
        ShortcutPublisher(context.applicationContext).remove(app)
}
