package com.tony.opengbox.core.engine.systemservice

import android.app.Notification
import android.app.NotificationChannel
import android.os.Parcel

/** Host notification keys include user, instance and guest tag. Keep legacy
 * untagged notifications cancellable for the original instance of user zero. */
data class GuestNotificationScope(
    val pkg: String, val user: Int = 0, val instance: Int = 1, val installation: String = "",
) {
    init {
        require(user >= 0 && instance > 0 && pkg.matches(Regex("[A-Za-z0-9_][A-Za-z0-9._]*")))
    }

    val key = if (user == 0 && instance == 1) pkg else "u$user:i$instance:$pkg"
    val deliveryKey = if (installation.isEmpty()) key else "$key@$installation"
    fun tag(tag: String?): String = if (tag == null) deliveryKey else "$deliveryKey|$tag"
    fun group(group: String) = "$key|$group"
    fun channel(id: String) = ChannelMapping.hostId(key, id)
}

data class NotificationRequest(val pkg: String, val tag: String?, val id: Int)

/** The system Parcel can contain live Binder objects in actions and click
 * targets. Read typed fields in place and always restore the caller's cursor. */
object GuestNotificationParcel {
    data class Delivery(val request: NotificationRequest, val notification: Notification?)

    private inline fun <T> decode(data: Parcel, owner: String, body: Parcel.() -> T?): T? {
        val position = data.dataPosition()
        return try {
            data.setDataPosition(0)
            data.enforceInterface(NotificationBridge.DESCRIPTOR)
            if (owner.isBlank() || data.readString() != owner) return null
            val result = data.body()
            result.takeIf { data.dataAvail() == 0 }
        } catch (_: Exception) {
            null
        } finally {
            data.setDataPosition(position)
        }
    }

    fun isCancelAll(data: Parcel, owner: String): Boolean = decode(data, owner) {
        if (dataAvail() != 4) return@decode null
        // The virtual user and instance come from the running guest, never this value.
        readInt() >= 0
    } == true

    fun read(data: Parcel, owner: String, posting: Boolean): Delivery? = decode(data, owner) {
        val op = readString()
        // The older cancellation signature had no opPkg, so op is the tag.
        val tag = if (!posting && dataAvail() == 8) op else readString()
        if (dataAvail() < if (posting) 12 else 8) return@decode null
        val id = readInt()
        val notification = if (posting) {
            if (readInt() != 1) return@decode null
            Notification.CREATOR.createFromParcel(this)
        } else null
        if (dataAvail() != 4) return@decode null
        readInt() // Android user, distinct from the virtual user
        Delivery(NotificationRequest(owner, tag, id), notification)
    }

    /** Only accept an inline ParceledListSlice of channels for this package.
     * Never scan arbitrary offsets or execute a continuation Binder. */
    fun channels(data: Parcel, owner: String): List<GuestChannel>? = decode(data, owner) {
        if (dataAvail() < 12 || readInt() != 1) return@decode null
        val count = readInt()
        if (count !in 1..1000 || readString() != NotificationChannel::class.java.name) return@decode null
        val channels = ArrayList<GuestChannel>(count)
        repeat(count) {
            if (dataAvail() < 4 || readInt() != 1) return@decode null
            val channel = NotificationChannel.CREATOR.createFromParcel(this)
            if (channel.id.isNullOrBlank() || !ChannelMapping.plausibleImportance(channel.importance)) return@decode null
            channels.add(GuestChannel(owner, channel.id, channel.name?.toString().orEmpty(),
                channel.importance, channel.sound?.toString(), channel.shouldVibrate(),
                channel.shouldShowLights(), channel.description))
        }
        channels
    }
}
