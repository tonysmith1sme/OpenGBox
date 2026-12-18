package com.tony.opengbox.core.engine.systemservice

import android.os.PersistableBundle

/** Route data belongs to the host. Keep even identically named guest keys intact. */
internal object JobRoutingExtras {
    private const val PAYLOAD = "opengbox.job.payload"
    private const val VERSION = "opengbox.job.version"
    private const val USER = "opengbox.job.user"
    private const val INSTANCE = "opengbox.job.instance"
    private const val INSTALLATION = "opengbox.job.installation"

    fun installation(source: PersistableBundle) = source.getString(INSTALLATION).orEmpty()

    fun wrap(scope: JobScope, cls: String, id: Int, guest: PersistableBundle, installation: String) = PersistableBundle().apply {
        putInt(VERSION, 2)
        putString("opengbox.job.package", scope.pkg)
        putString("opengbox.job.class", cls)
        putInt("opengbox.job.id", id)
        putString("opengbox.job.namespace", scope.namespace.orEmpty())
        putInt(USER, scope.user)
        putInt(INSTANCE, scope.instance)
        putString(INSTALLATION, installation)
        putPersistableBundle(PAYLOAD, PersistableBundle(guest))
    }

    fun scope(source: PersistableBundle): JobScope? {
        val pkg = source.getString("opengbox.job.package") ?: return null
        val namespace = source.getString("opengbox.job.namespace")?.takeIf { it.isNotEmpty() }
        if (!source.containsKey(VERSION)) return JobScope(pkg, 0, 1, namespace)
        if (source.getInt(VERSION) != 2 || source.getPersistableBundle(PAYLOAD) == null) return null
        val user = source.getInt(USER, -1)
        val instance = source.getInt(INSTANCE, 0)
        if (user < 0 || instance <= 0) return null
        return JobScope(pkg, user, instance, namespace)
    }

    fun guestCopy(source: PersistableBundle): PersistableBundle {
        if (source.getInt(VERSION) == 2) return PersistableBundle(requireNotNull(source.getPersistableBundle(PAYLOAD)))
        return PersistableBundle(source).apply {
            remove("opengbox.job.package")
            remove("opengbox.job.class")
            remove("opengbox.job.id")
            remove("opengbox.job.namespace")
        }
    }
}
