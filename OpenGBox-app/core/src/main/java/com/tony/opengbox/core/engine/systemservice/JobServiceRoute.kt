package com.tony.opengbox.core.engine.systemservice

import android.app.job.JobService
import android.content.Context
import android.os.PersistableBundle
import com.tony.opengbox.core.ContainerEngine

/** Only an installed guest's declared JobService may be dispatched by the OS
 * proxy. Revalidate on delivery because the package may have been replaced. */
internal object JobServiceRoute {
    fun eligible(context: Context, scope: JobScope, cls: String, installation: String): Boolean {
        val engine = ContainerEngine.get(context)
        if (scope.user != engine.settings.currentUserId) return false
        val app = engine.registry.find(scope.pkg, scope.instance) ?: return false
        if (app.userId != scope.user || app.installationId != installation) return false
        val info = engine.services.declaredService(app, cls) ?: return false
        return info.permission == JobService.PERMISSION_BIND
    }

    fun matches(context: Context, scope: JobScope, extras: PersistableBundle, hostId: Int): Boolean {
        val cls = extras.getString("opengbox.job.class") ?: return false
        // The old direct framework bridge used the original id and no version.
        if (extras.containsKey("opengbox.job.version") || extras.containsKey("opengbox.job.id")) {
            if (!extras.containsKey("opengbox.job.id")) return false
            val key = scope.key(extras.getInt("opengbox.job.id"))
            if (JobIdStore.get(context).find(key) != hostId) return false
        }
        return eligible(context, scope, cls, JobRoutingExtras.installation(extras))
    }
}
