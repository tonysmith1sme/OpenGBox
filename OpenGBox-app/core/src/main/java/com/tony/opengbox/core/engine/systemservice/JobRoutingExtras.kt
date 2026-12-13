package com.tony.opengbox.core.engine.systemservice

import android.os.PersistableBundle

/** Strip only the routing envelope; preserve guest payload keys. */
internal object JobRoutingExtras {
    fun guestCopy(source: PersistableBundle): PersistableBundle = PersistableBundle(source).apply {
        remove("opengbox.job.package")
        remove("opengbox.job.class")
        remove("opengbox.job.id")
        remove("opengbox.job.namespace")
    }
}
