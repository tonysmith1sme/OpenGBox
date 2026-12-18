package com.tony.opengbox

import android.app.Notification
import android.app.NotificationChannel
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.engine.systemservice.*
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/** Synthetic notifications only. Does not post to or read the system tray. */
class GuestNotificationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val pkg = "example.messenger"
    private val scope = GuestNotificationScope(pkg, 2, 3)
    private fun builder() = Notification.Builder(context, "inbox")
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("Messages")

    private inline fun parcel(block: Parcel.() -> Unit) {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(NotificationBridge.DESCRIPTOR)
            data.writeString(pkg)
            data.block()
        } finally { data.recycle() }
    }

    @Test fun fallbackClickIdentityChangesOnReinstallWithoutPostingAnyNotification() {
        val engine = com.tony.opengbox.core.ContainerEngine.get(context)
        val probe = requireNotNull(engine.registry.find("com.tony.opengbox.probe"))
        val bridge = NotificationBridge(context)
        val open = NotificationBridge::class.java.getDeclaredMethod("openIntent", GuestNotificationScope::class.java)
        open.isAccessible = true
        fun token(guest: com.tony.opengbox.core.engine.model.InstalledApp) =
            open.invoke(bridge, GuestNotificationScope(guest.packageName, guest.userId, guest.instanceId)) as PendingIntent
        val held = mutableListOf<PendingIntent>()
        try {
            var instance = 0
            withProbeCopy(engine, probe) { first ->
                instance = first.instanceId
                held += token(first)
                assertEquals(held.first(), token(first))
            }
            withProbeCopy(engine, probe) { fresh ->
                assertEquals(instance, fresh.instanceId)
                held += token(fresh)
                assertNotEquals(held.first(), held.last())
            }
        } finally { held.forEach { it.cancel() } }
    }

    @Test fun liveBinderActionsAndDismissalSurviveParcelAndHostRendering() {
        val action = "fixture.reply." + UUID.randomUUID()
        val received = LinkedBlockingQueue<Intent>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) { received.offer(intent) }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        val input = RemoteInput.Builder("text").setLabel("Reply").build()
        val callback = Intent(action).setPackage(context.packageName)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val token = PendingIntent.getBroadcast(context, 1, callback, flags)
        val dismiss = PendingIntent.getBroadcast(context, 2, callback, PendingIntent.FLAG_IMMUTABLE)
        try {
            val reply = Notification.Action.Builder(
                Icon.createWithResource(context, android.R.drawable.ic_menu_send), "Reply", token,
            ).addRemoteInput(input).setAllowGeneratedReplies(false)
            if (Build.VERSION.SDK_INT >= 28) reply.setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            if (Build.VERSION.SDK_INT >= 31) reply.setAuthenticationRequired(true)
            val source = builder().setContentIntent(token).setDeleteIntent(dismiss)
                .addAction(reply.build()).setVisibility(Notification.VISIBILITY_SECRET)
                .setGroup("chats").setSortKey("1").setAutoCancel(true).setOnlyAlertOnce(true).build()
            parcel {
                writeString(context.packageName)
                writeString("thread|7")
                writeInt(7)
                writeInt(1)
                source.writeToParcel(this, 0)
                writeInt(0)
                val position = dataPosition()
                assertNull(GuestNotificationParcel.read(this, context.packageName, true))
                val route = requireNotNull(GuestNotificationParcel.read(this, pkg, true))
                assertEquals(position, dataPosition())
                assertEquals(NotificationRequest(pkg, "thread|7", 7), route.request)
                val original = requireNotNull(route.notification)
                val built = GuestNotificationRenderer.build(context, "host", scope, "Fixture", original,
                    NotificationSnapshotReader.read(original)) { error("Must preserve the supplied click token") }
                assertEquals("host", built.channelId)
                assertEquals(token, built.contentIntent)
                assertEquals(dismiss, built.deleteIntent)
                assertEquals(Notification.VISIBILITY_SECRET, built.visibility)
                assertEquals(scope.group("chats"), built.group)
                assertEquals("1", built.sortKey)
                assertTrue(built.flags and Notification.FLAG_AUTO_CANCEL != 0)
                assertTrue(built.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
                val button = built.actions.single()
                assertFalse(button.allowGeneratedReplies)
                if (Build.VERSION.SDK_INT >= 28) assertEquals(Notification.Action.SEMANTIC_ACTION_REPLY, button.semanticAction)
                if (Build.VERSION.SDK_INT >= 31) assertTrue(button.isAuthenticationRequired)
                assertEquals("text", button.remoteInputs.single().resultKey)
                val result = Intent()
                RemoteInput.addResultsToIntent(button.remoteInputs, result, Bundle().apply { putString("text", "sample") })
                button.actionIntent.send(context, 0, result)
                val delivered = requireNotNull(received.poll(5, TimeUnit.SECONDS))
                assertEquals("sample", RemoteInput.getResultsFromIntent(delivered).getString("text"))
                built.deleteIntent.send()
                assertNotNull(received.poll(5, TimeUnit.SECONDS))
            }
        } finally {
            token.cancel()
            dismiss.cancel()
            context.unregisterReceiver(receiver)
        }
    }

    @Test fun customViewFallbackKeepsBothKindsOfDownloadProgress() {
        val missingLayout = 0x7f0f7ffe
        assertTrue(runCatching { context.resources.getLayout(missingLayout) }.isFailure)
        for (spinning in listOf(true, false)) {
            val max = if (spinning) 0 else 100
            val source = builder().setProgress(max, if (spinning) 0 else 42, spinning)
                .setCustomContentView(RemoteViews(context.packageName, missingLayout))
                .setAutoCancel(true).setTicker("Downloading").build()
            val result = GuestNotificationRenderer.build(context, "host", scope, "Fixture", source,
                NotificationSnapshotReader.read(source), foreground = true)
            assertNull(result.contentView)
            assertEquals(spinning, result.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
            assertEquals(max, result.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
            if (!spinning) assertEquals(42, result.extras.getInt(Notification.EXTRA_PROGRESS))
            assertEquals("Downloading", result.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertTrue(result.flags and Notification.FLAG_ONGOING_EVENT != 0)
            assertFalse(result.flags and Notification.FLAG_AUTO_CANCEL != 0)
        }
    }

    @Suppress("DEPRECATION")
    @Test fun messagingStyleKeepsTextAndHistoryWithoutLeakingGuestAttachments() {
        val chat = Notification.MessagingStyle("Fixture")
            .setConversationTitle("Project")
            .addHistoricMessage(Notification.MessagingStyle.Message("first", 1L, "A"))
            .addMessage(Notification.MessagingStyle.Message("next", 2L, "B")
                .setData("image/png", android.net.Uri.parse("content://example.messenger/private")))
        if (Build.VERSION.SDK_INT >= 28) chat.setGroupConversation(true)
        val source = builder().setStyle(chat).build()
        val result = GuestNotificationRenderer.build(context, "host", scope, "Fixture", source,
            NotificationSnapshotReader.read(source))
        val rendered = requireNotNull(
            androidx.core.app.NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(result),
        )
        assertEquals("Project", rendered.conversationTitle.toString())
        assertEquals("first", rendered.historicMessages.single().text.toString())
        val message = rendered.messages.single()
        assertEquals("next", message.text.toString())
        assertEquals("B", message.person?.name.toString())
        assertEquals(2L, message.timestamp)
        assertNull(message.dataUri)
        if (Build.VERSION.SDK_INT >= 28) assertTrue(rendered.isGroupConversation)
    }

    @Test fun cancellationAcceptsBothLayoutsWithAndWithoutTags() {
        for (op in listOf(true, false)) for (tag in listOf(null, "abc", "")) parcel {
            if (op) writeString(context.packageName)
            writeString(tag)
            writeInt(91)
            writeInt(0)
            val delivery = requireNotNull(GuestNotificationParcel.read(this, pkg, false))
            assertEquals(NotificationRequest(pkg, tag, 91), delivery.request)
            assertNull(delivery.notification)
            assertNull(GuestNotificationParcel.read(this, pkg, true))
        }
    }

    @Test fun bulkCancelChecksOwnerAndCompleteParcelAndRestoresCursor() = parcel {
        assertFalse(GuestNotificationParcel.isCancelAll(this, pkg))
        writeInt(0)
        val after = dataPosition()
        assertFalse(GuestNotificationParcel.isCancelAll(this, "fixture.other"))
        assertTrue(GuestNotificationParcel.isCancelAll(this, pkg))
        assertEquals(after, dataPosition())
        writeInt(1)
        assertFalse(GuestNotificationParcel.isCancelAll(this, pkg))
        assertEquals(after + 4, dataPosition())
    }

    @Test fun bulkCancelRemovesOnlyAnInstallationsNonServiceNotifications() {
        val active = mutableSetOf<Pair<String, Int>>()
        val publish: (String, Int) -> Unit = { tag, id -> active.add(tag to id) }
        val cancel: (String, Int) -> Unit = { tag, id -> assertTrue(active.remove(tag to id)) }
        val current = scope.copy(installation = "current")
        val others = listOf(scope, current.copy(instance = 1), current.copy(user = 0),
            current.copy(pkg = "example.messenger.plus"), current.copy(installation = "previous"))
        GuestNotificationLedger(context, null).use { db ->
            for (owner in others) db.post(owner, "a", 81, false, publish)
            assertTrue(db.post(current, "a", 81, false, publish))
            assertFalse(db.post(current, "a", 81, false, publish))
            db.post(current, "", 81, false, publish)
            db.post(current, null, 81, false, publish)
            db.post(current, "a|b", 82, false, publish)
            db.post(current, null, 99, true, publish)
            db.post(current, null, 99, false, publish)
            db.cancel(current, "a|b", 82, cancel)
            assertEquals(3, db.cancelAll(current, remove = cancel))
            assertEquals(0, db.cancelAll(current, remove = cancel))
            assertTrue(current.tag(null) to 99 in active)
            assertEquals(1, db.cancelAll(current, true, cancel))
            assertEquals(others.map { it.tag("a") to 81 }.toSet(), active)
        }
    }

    @Test fun interruptedPostAndFailedCancellationCanBeRetriedAfterReopen() {
        val name = "fixture-notifications-${UUID.randomUUID()}.db"
        check(!context.getDatabasePath(name).exists())
        try {
            GuestNotificationLedger(context, name).use { db ->
                assertTrue(runCatching { db.post(scope, null, 1, false) { _, _ -> error("publish") } }.isFailure)
                db.post(scope, "inbox", 2, false) { _, _ -> }
                db.post(scope, null, 3, false) { _, _ -> }
                assertEquals(1, db.cancelAll(scope) { _, id -> if (id == 2) error("remove") })
            }
            GuestNotificationLedger(context, name).use { db ->
                val removed = mutableListOf<Int>()
                assertEquals(1, db.cancelAll(scope) { _, id -> removed.add(id) })
                assertEquals(listOf(2), removed)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun earlierBulkCancellationCannotEraseAReplacementWithTheSameAddress() {
        GuestNotificationLedger(context, null).use { db ->
            db.post(scope, null, 1, false) { _, _ -> }
            db.post(scope, null, 2, false) { _, _ -> }
            val removed = mutableListOf<Int>()
            assertEquals(1, db.cancelAll(scope) { _, id ->
                removed.add(id)
                if (id == 1) db.post(scope, null, 2, false) { _, _ -> }
            })
            assertEquals(listOf(1), removed)
            assertEquals(1, db.cancelAll(scope) { _, id -> removed.add(id) })
            assertEquals(listOf(1, 2), removed)
        }
    }

    @Test fun typedChannelListOnlyMatchesItsOwnPackageAndCompletePayload() = parcel {
        writeInt(1)
        writeInt(2)
        writeString(NotificationChannel::class.java.name)
        for (id in listOf("sync", "chat")) {
            writeInt(1)
            NotificationChannel(id, id, 2).writeToParcel(this, 0)
        }
        assertNull(GuestNotificationParcel.channels(this, context.packageName))
        val channels = requireNotNull(GuestNotificationParcel.channels(this, pkg))
        assertEquals(listOf("sync", "chat"), channels.map { it.id })
        assertTrue(channels.all { it.packageName == pkg && it.importance == 2 })
        writeInt(1)
        assertNull(GuestNotificationParcel.channels(this, pkg))
    }

    @Test fun truncatedAndAbsentNotificationAreRejectedWithoutMovingTheCursor() = parcel {
        writeString(pkg)
        writeString(null)
        writeInt(13)
        writeInt(0)
        writeInt(0)
        val end = dataPosition()
        assertNull(GuestNotificationParcel.read(this, pkg, true))
        setDataSize(end - 8)
        setDataPosition(0)
        assertNull(GuestNotificationParcel.read(this, pkg, true))
        assertEquals(0, dataPosition())
    }
}
