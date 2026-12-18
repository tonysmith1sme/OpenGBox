package com.tony.opengbox.core.engine.systemservice

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import com.tony.opengbox.core.engine.model.InstalledApp

/** Only decorate a caller-requested chooser. Advanced chooser contracts, URI
 * grants and attachments stay with Android. Do not allocate any guest slot
 * until the user explicitly selects a destination. */
internal object GuestShareChooser {
    const val SOURCE = "opengbox.share.source"
    const val SOURCE_INSTANCE = "opengbox.share.instance"
    const val INSTALLATION = "opengbox.share.installation"
    const val USER = "opengbox.share.user"
    const val PICKER = "opengbox.share.picker"

    private val supported = setOf(Intent.EXTRA_INTENT, Intent.EXTRA_TITLE, Intent.EXTRA_EXCLUDE_COMPONENTS)
    private const val WRITE_GRANTS = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION

    @Suppress("DEPRECATION")
    fun request(picker: Intent): Intent? {
        if (picker.action != Intent.ACTION_CHOOSER || picker.component != null || picker.`package` != null ||
            picker.selector != null || picker.flags and WRITE_GRANTS != 0 ||
            picker.extras?.keySet()?.any { it !in supported } == true) return null
        val target = picker.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return null
        if (target.component != null || target.`package` != null || target.selector != null ||
            target.hasExtra(Intent.EXTRA_STREAM) || target.flags and WRITE_GRANTS != 0) return null
        for (clip in listOfNotNull(target.clipData, picker.clipData)) {
            for (i in 0 until clip.itemCount) {
                val item = clip.getItemAt(i)
                if (item.uri != null || item.intent != null) return null
            }
        }
        return when (target.action) {
            Intent.ACTION_SEND -> target.takeIf { it.type?.startsWith("text/") == true && it.data == null }
            Intent.ACTION_VIEW -> target.takeIf { it.scheme == "https" || it.scheme == "http" }
            else -> null
        }
    }

    @Suppress("DEPRECATION")
    fun candidates(
        pm: PackageManager, owner: InstalledApp, visible: Set<String>, picker: Intent,
    ): List<ResolveInfo> {
        if (pm !is GuestPackageManager) return emptyList()
        val target = request(picker) ?: return emptyList()
        val exclusions = picker.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)
            ?.filterIsInstance<ComponentName>().orEmpty().toSet()
        return pm.queryIntentActivities(target, PackageManager.MATCH_DEFAULT_ONLY).filter {
            val info = it.activityInfo ?: return@filter false
            info.packageName in visible && ComponentName(info.packageName, info.name) !in exclusions &&
                (info.packageName == owner.packageName || info.exported && info.permission.isNullOrBlank())
        }.distinctBy { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
    }

    fun wrap(
        picker: Intent, host: String, owner: InstalledApp?, pm: PackageManager, packages: Set<String>,
    ): Intent? {
        if (owner == null || picker.action != Intent.ACTION_CHOOSER) return null
        val matches = try { candidates(pm, owner, packages, picker) } catch (_: RuntimeException) { return null }
        if (matches.isEmpty()) return null
        return Intent().apply {
            component = ComponentName(host, GuestChooserActivity::class.java.name)
            flags = picker.flags and (Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            putExtra(SOURCE, owner.packageName)
            putExtra(SOURCE_INSTANCE, owner.instanceId)
            putExtra(INSTALLATION, owner.installationId)
            putExtra(USER, owner.userId)
            putExtra(PICKER, Intent(picker))
        }
    }
}
