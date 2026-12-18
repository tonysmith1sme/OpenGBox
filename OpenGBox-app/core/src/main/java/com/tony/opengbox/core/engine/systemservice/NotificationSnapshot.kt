package com.tony.opengbox.core.engine.systemservice

import android.app.Notification
import android.app.PendingIntent

/**
 * 一条 guest 通知里"我们能保留的部分"。
 *
 * 为什么需要快照：guest 的 `Notification` 里**图标、渠道、样式引用的都是 guest 的资源 id**，
 * 直接拿它去 `notify()` 会按宿主资源去解（图标错乱，甚至崩）。
 * 所以按字段重建，只搬运"与资源无关"的内容。
 */
data class NotificationSnapshot(
    val title: String?,
    val text: String?,
    val bigText: String?,
    val subText: String?,
    /** 0 表示没有进度条。 */
    val progressMax: Int,
    val progress: Int,
    val indeterminate: Boolean,
    val ongoing: Boolean,
    val number: Int,
    val category: String?,
    val actions: List<ActionSnapshot>,
    /** guest 的点击目标（[com.tony.opengbox.core.engine.systemservice.AmHook] 已把它改写成本容器页）。 */
    val contentIntent: PendingIntent?,
) {
    data class ActionSnapshot(
        val title: String,
        /** 改写后的 PendingIntent：点下去会打开容器页并带上这条 action 的原 Intent。 */
        val intent: PendingIntent?,
        val inputs: List<android.app.RemoteInput> = emptyList(),
        val allowGeneratedReplies: Boolean = false,
        val semanticAction: Int = 0,
        val authenticationRequired: Boolean = false,
    )
}

/**
 * 从 `Notification` 抽取快照（Android API 侧，不做单测；纯逻辑部分见 [NotificationSnapshot]）。
 *
 * 注意 action 的 `PendingIntent` **直接复用 guest 的对象**：
 * 它在创建阶段就被 `AmHook` 改写成"打开容器页 + 原 Intent"，所以按钮点下去会回到容器里，
 * 由 guest 自己处理 —— 我们不需要（也拿不到）action 的原始 Intent。
 */
object NotificationSnapshotReader {

    fun read(notification: Notification): NotificationSnapshot {
        val extras = notification.extras
        val actions = runCatching {
            notification.actions.orEmpty().map { action ->
                NotificationSnapshot.ActionSnapshot(
                    title = action.title?.toString().orEmpty(),
                    intent = action.actionIntent,
                    inputs = (action.remoteInputs.orEmpty().asList() +
                        action.dataOnlyRemoteInputs.orEmpty().asList()).distinctBy { it.resultKey },
                    allowGeneratedReplies = action.allowGeneratedReplies,
                    semanticAction = if (android.os.Build.VERSION.SDK_INT >= 28) action.semanticAction else 0,
                    authenticationRequired = android.os.Build.VERSION.SDK_INT >= 31 && action.isAuthenticationRequired,
                )
            }
        }.getOrDefault(emptyList())

        val max = extras?.getInt(Notification.EXTRA_PROGRESS_MAX, 0) ?: 0
        return NotificationSnapshot(
            title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.takeIf { it.isNotBlank() },
            text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() },
            bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.takeIf { it.isNotBlank() },
            subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.takeIf { it.isNotBlank() },
            progressMax = max,
            progress = extras?.getInt(Notification.EXTRA_PROGRESS, 0) ?: 0,
            indeterminate = extras?.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false) == true,
            ongoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0,
            number = notification.number,
            category = notification.category,
            actions = actions,
            contentIntent = notification.contentIntent,
        )
    }
}

/** 通知 → 容器页 extras 的纯映射（可单测）。 */
object NotificationExtras {

    const val EXTRA_FROM_NOTIFICATION = PendingIntentRoute.KEY_FROM_PENDING_INTENT

    /**
     * 点击通知时要带进容器页的 extras。
     *
     * `contentIntentUri` 为空表示 guest 没给点击目标（或改写失败），
     * 这时只带包名 —— 容器页照常打开首页。
     */
    fun containerExtras(pkg: String, contentIntentUri: String? = null): Map<String, Any> = buildMap {
        put(PendingIntentRoute.KEY_PACKAGE, pkg)
        if (!contentIntentUri.isNullOrBlank()) {
            put(PendingIntentRoute.KEY_ORIGINAL_URI, contentIntentUri)
        }
        put(PendingIntentRoute.KEY_FROM_PENDING_INTENT, true)
    }
}
