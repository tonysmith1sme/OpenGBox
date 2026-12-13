package com.tony.opengbox.core.engine.systemservice

import android.content.ComponentName
import android.content.Intent
import android.net.Uri

/** Preserve framework filter identity while replacing the uninstalled target. */
object PendingIntentIdentity {
    fun wrap(original: Intent, proxy: ComponentName, guestPackage: String, instanceId: Int): Intent =
        original.cloneFilter().apply {
            // cloneFilter omits extras; the original payload is attached by the caller.
            flags = original.flags
            clipData = original.clipData
            setPackage(null)
            component = proxy
            val target = original.component?.flattenToString().orEmpty()
            addCategory("opengbox.pending.identity:" + Uri.encode("$guestPackage|$instanceId|${original.`package`.orEmpty()}|$target"))
        }
}
