package com.tony.opengbox.core.engine.client

import android.content.Intent
import com.tony.opengbox.core.engine.proxy.ProxyActivity
import com.tony.opengbox.core.engine.systemservice.PendingIntentIdentity

/** Decode only after the guest class loader is available. */
object GuestIntentEnvelope {
    const val ORIGINAL = "opengbox.extra.original_intent"

    fun restore(envelope: Intent, loader: ClassLoader): Intent {
        envelope.setExtrasClassLoader(loader)
        @Suppress("DEPRECATION")
        val original = envelope.getParcelableExtra<Intent>(ORIGINAL)
            ?: envelope.getStringExtra(ProxyActivity.EXTRA_ORIGINAL_URI)
                ?.let { Intent.parseUri(it, Intent.URI_INTENT_SCHEME) }
            ?: envelope
        return Intent(original).apply {
            setExtrasClassLoader(loader)
            if (original !== envelope) PendingIntentIdentity.restoreDelivered(envelope, this)
            setExtrasClassLoader(loader)
        }
    }
}
