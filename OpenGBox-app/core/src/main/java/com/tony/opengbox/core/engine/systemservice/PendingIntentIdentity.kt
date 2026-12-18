package com.tony.opengbox.core.engine.systemservice

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import com.tony.opengbox.core.engine.client.GuestIntentEnvelope

/** Preserve framework filter identity while replacing the uninstalled target. */
object PendingIntentIdentity {
    private const val IDENTITY = "opengbox.extra.pending_identity"

    fun wrap(
        original: Intent, proxy: ComponentName, guestPackage: String, instanceId: Int,
        userId: Int = 0, creator: String = guestPackage,
        installation: String = "", creatorInstallation: String? = null,
    ): Intent =
        original.cloneFilter().apply {
            // Leave data, type and AMS's parallel resolvedTypes array untouched.
            // A provider may have supplied a MIME type absent from the Intent.
            flags = original.flags
            clipData = original.clipData
            sourceBounds = original.sourceBounds
            setPackage(null)
            component = proxy
            val target = original.component?.flattenToString().orEmpty()
            val parts = mutableListOf(
                userId.toString(), creator, guestPackage, instanceId.toString(), original.`package`.orEmpty(), target,
            )
            // Preserve the filter identity of pre-migration registrations only.
            if (installation.isNotEmpty() || !creatorInstallation.isNullOrEmpty()) {
                parts.add(installation)
                parts.add(creatorInstallation.orEmpty())
            }
            val identity = "opengbox.pending.identity:" + parts.joinToString("|") { Uri.encode(it) }
            addCategory(identity)
            putExtra(IDENTITY, identity)
            putExtra(GuestIntentEnvelope.ORIGINAL, Intent(original))
        }

    /** Android already applied mutability and fill-in flags to the outer intent.
     * Keep the original destination and merge only delivered, non-routing data. */
    internal fun restoreDelivered(envelope: Intent, original: Intent) {
        val identity = envelope.getStringExtra(IDENTITY) ?: return
        original.action = envelope.action
        original.setDataAndType(envelope.data, envelope.type)
        original.sourceBounds = envelope.sourceBounds
        original.clipData = envelope.clipData
        if (android.os.Build.VERSION.SDK_INT >= 29) original.identifier = envelope.identifier
        if (!envelope.hasCategory(identity)) {
            original.categories?.toList()?.forEach { original.removeCategory(it) }
            envelope.categories?.forEach { original.addCategory(it) }
        }
        val delivered = envelope.extras ?: return
        delivered.keySet().filter { it.startsWith("opengbox.extra.") }.forEach { delivered.remove(it) }
        if (!delivered.isEmpty) {
            // Intent.fillIn gives the creator's existing extras precedence.
            original.extras?.let { delivered.putAll(it) }
            original.replaceExtras(delivered)
        }
    }
}
