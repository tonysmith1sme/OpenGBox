package com.tony.opengbox.core.engine.systemservice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle

/**
 * 桌面角标（badge）。
 *
 * Android 官方没有"第三方应用直接设角标"的 API，能用的只有两条路：
 *
 * 1. **通知自带的数字**（`Notification.number`）：AOSP 与多数启动器（含华为 EMUI/HarmonyOS 桌面）
 *    会显示在通知圆点上，这是最"正规"的角标来源；
 * 2. **厂商启动器的广播**：华为/三星/小米等历史上支持
 *    `com.huawei.android.launcher.action.CHANGE_BADGE` 之类的广播（无公开文档、随版本变化）。
 *
 * 本类的策略：**把 1 做扎实，把 2 做成 best-effort**。
 * 广播一律 `try/catch` 包住，失败不影响通知本身。
 */
object BadgeTargets {

    data class Target(val action: String, val packageKey: String, val classKey: String?, val countKey: String)

    /**
     * 已知厂商启动器的角标广播（`count = 0` 表示清除）。
     * 顺序无所谓：全部发一遍，谁认识谁响应。
     */
    fun targets(): List<Target> = listOf(
        Target(
            action = "com.huawei.android.launcher.changebadgenumber",
            packageKey = "package",
            classKey = "class",
            countKey = "badgenumber",
        ),
        Target(
            action = "com.huawei.android.launcher.action.CHANGE_BADGE",
            packageKey = "package",
            classKey = "class",
            countKey = "badgenumber",
        ),
        Target(
            action = "android.intent.action.BADGE_COUNT_UPDATE",
            packageKey = "badge_count_package_name",
            classKey = "badge_count_class_name",
            countKey = "badge_count",
        ),
        Target(
            action = "com.samsung.android.launcher.BADGE_COUNT_UPDATE",
            packageKey = "badge_count_package_name",
            classKey = "badge_count_class_name",
            countKey = "badge_count",
        ),
        Target(
            action = "com.miui.home.launcher.action.UPDATE_BADGE",
            packageKey = "package",
            classKey = "class",
            countKey = "badge_count",
        ),
    )

    /**
     * 为一组角标目标生成 extras（**纯 Map**，便于单测；转 Bundle 在 [BadgePusher] 里做）。
     */
    fun extras(target: Target, hostPackage: String, entryClass: String, count: Int): Map<String, Any> =
        buildMap {
            put(target.packageKey, hostPackage)
            target.classKey?.let { put(it, entryClass) }
            put(target.countKey, count)
        }
}

/** 干活的部分：真正去发广播 + 记每个 guest 的角标数。 */
class BadgePusher(private val context: Context) {

    private val counts = HashMap<String, Int>()

    @Synchronized
    fun onNotify(guestPackage: String, requestedNumber: Int) {
        val next = if (requestedNumber > 0) requestedNumber else (counts[guestPackage] ?: 0) + 1
        counts[guestPackage] = next
        push(counts.values.sum())
    }

    @Synchronized
    fun onCancel(guestPackage: String) {
        val next = ((counts[guestPackage] ?: 1) - 1).coerceAtLeast(0)
        if (next == 0) counts.remove(guestPackage) else counts[guestPackage] = next
        push(counts.values.sum())
    }

    @Synchronized
    fun clear(guestPackage: String) {
        if (counts.remove(guestPackage) != null) push(counts.values.sum())
    }

    @Synchronized
    fun current(): Int = counts.values.sum()

    private fun push(count: Int) {
        val entry = "${context.packageName}.MainActivity"
        BadgeTargets.targets().forEach { target ->
            runCatching {
                val extras = BadgeTargets.extras(target, context.packageName, entry, count)
                val bundle = Bundle().apply {
                    extras.forEach { (key, value) ->
                        when (value) {
                            is Int -> putInt(key, value)
                            else -> putString(key, value.toString())
                        }
                    }
                }
                val intent = Intent(target.action).apply {
                    target.classKey?.let { putExtra(it, entry) }
                    putExtra(target.packageKey, context.packageName)
                    putExtra(target.countKey, count)
                    putExtras(bundle)
                }
                context.sendBroadcast(intent)
            }
        }
    }
}
