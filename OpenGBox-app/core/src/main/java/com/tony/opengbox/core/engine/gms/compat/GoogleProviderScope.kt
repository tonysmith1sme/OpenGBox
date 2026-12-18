package com.tony.opengbox.core.engine.gms.compat

import com.tony.opengbox.core.engine.gms.compat.GmsPackageState.Companion.GMS_PACKAGE
import com.tony.opengbox.core.engine.gms.compat.GmsPackageState.Companion.GSF_PACKAGE

/** These are guest lookup keys, never authorities to register in the host APK.
 * microG supplies GServices from the GMS package, while GSF can own it separately. */
internal object GoogleProviderScope {
    private const val GSERVICES = "com.google.android.gsf.gservices"
    val authorities = setOf(GSERVICES, "com.google.android.gms.phenotype", "com.google.android.gms.chimera")

    fun mayDeclare(aliases: String?, owner: String?): Boolean =
        aliases.orEmpty().split(';').all {
            val authority = it.trim()
            authority !in authorities || owner == GMS_PACKAGE || (authority == GSERVICES && owner == GSF_PACKAGE)
        }

    /** No guest services installed: preserve normal device resolution. Once a
     * guest owns the scope, a missing or disabled provider must stay missing. */
    fun isGuestOnly(authority: String?, installed: (String) -> Boolean): Boolean =
        authority in authorities &&
            (installed(GMS_PACKAGE) || (authority == GSERVICES && installed(GSF_PACKAGE)))

    @JvmStatic
    fun isGuestOnly(authority: String?, state: GmsPackageState): Boolean =
        isGuestOnly(authority) { state.installed(it) != null }

    fun shadowsDevice(aliases: String?, state: GmsPackageState): Boolean =
        aliases.orEmpty().split(';').any { isGuestOnly(it.trim(), state) }
}
