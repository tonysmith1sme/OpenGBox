package com.tony.opengbox.core.engine.systemservice

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import androidx.core.app.NotificationCompat

/** Rebuild guest notifications with host resources. A missing custom layout
 * must not discard a valid reply action, dismiss callback or progress bar. */
object GuestNotificationRenderer {
    fun build(
        context: Context,
        channel: String,
        scope: GuestNotificationScope,
        label: String,
        original: Notification,
        snapshot: NotificationSnapshot,
        foreground: Boolean = false,
        open: (() -> PendingIntent?)? = null,
    ): Notification {
        fun flag(value: Int) = original.flags and value != 0
        val pinned = foreground || snapshot.ongoing
        val builder = Notification.Builder(context, channel)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(snapshot.title ?: label)
            .setContentText(snapshot.text ?: snapshot.bigText ?: original.tickerText?.toString())
            .setOngoing(pinned)
            .setAutoCancel(!pinned && flag(Notification.FLAG_AUTO_CANCEL))
            .setOnlyAlertOnce(flag(Notification.FLAG_ONLY_ALERT_ONCE))
            .setLocalOnly(flag(Notification.FLAG_LOCAL_ONLY))
            .setVisibility(original.visibility)
            .setWhen(original.`when`)
            .setShowWhen(original.extras?.getBoolean(Notification.EXTRA_SHOW_WHEN) == true)
            .setUsesChronometer(original.extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER) == true)
            .setTimeoutAfter(original.timeoutAfter)
            .setContentIntent(snapshot.contentIntent ?: open?.invoke())
            .setDeleteIntent(original.deleteIntent)
        original.group?.let {
            builder.setGroup(scope.group(it))
                .setGroupSummary(flag(Notification.FLAG_GROUP_SUMMARY))
                .setGroupAlertBehavior(original.groupAlertBehavior)
                .setSortKey(original.sortKey)
        }
        val chat = runCatching { messaging(original) }.getOrNull()
        if (chat != null) builder.setStyle(chat)
        else snapshot.bigText?.let { builder.setStyle(Notification.BigTextStyle().bigText(it)) }
        snapshot.subText?.let { builder.setSubText(it) }
        if (snapshot.progressMax > 0 || snapshot.indeterminate) {
            builder.setProgress(snapshot.progressMax, snapshot.progress, snapshot.indeterminate)
        }
        if (snapshot.number > 0) builder.setNumber(snapshot.number)
        snapshot.category?.let { builder.setCategory(it) }
        val icon = Icon.createWithResource(context, android.R.drawable.ic_menu_more)
        snapshot.actions.forEach { action ->
            val target = action.intent ?: return@forEach
            val button = Notification.Action.Builder(icon, action.title.ifBlank { "打开" }, target)
                .setAllowGeneratedReplies(action.allowGeneratedReplies)
            if (Build.VERSION.SDK_INT >= 28) button.setSemanticAction(action.semanticAction)
            if (Build.VERSION.SDK_INT >= 31) button.setAuthenticationRequired(action.authenticationRequired)
            action.inputs.forEach { button.addRemoteInput(it) }
            builder.addAction(button.build())
        }
        return builder.build()
    }

    /** Copy display text only. Guest resource icons, content URIs and arbitrary
     * extras are not necessarily readable in SystemUI. */
    @Suppress("DEPRECATION")
    private fun messaging(original: Notification): Notification.MessagingStyle? {
        if (original.extras?.containsKey(Notification.EXTRA_MESSAGES) != true) return null
        val source = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(original) ?: return null
        val self = source.user.name?.toString()?.takeIf { it.isNotBlank() } ?: return null
        fun copy(message: NotificationCompat.MessagingStyle.Message): Notification.MessagingStyle.Message? {
            val text = message.text?.toString() ?: return null
            return Notification.MessagingStyle.Message(text, message.timestamp, message.person?.name?.toString())
        }
        val messages = source.messages.mapNotNull(::copy)
        if (messages.isEmpty()) return null
        return Notification.MessagingStyle(self).apply {
            source.conversationTitle?.let { setConversationTitle(it.toString()) }
            if (Build.VERSION.SDK_INT >= 28) setGroupConversation(source.isGroupConversation)
            source.historicMessages.mapNotNull(::copy).forEach { addHistoricMessage(it) }
            messages.forEach { addMessage(it) }
        }
    }
}
