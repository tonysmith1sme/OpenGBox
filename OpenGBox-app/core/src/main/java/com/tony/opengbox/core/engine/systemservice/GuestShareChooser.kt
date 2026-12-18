package com.tony.opengbox.core.engine.systemservice

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Process
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import com.tony.opengbox.core.engine.model.InstalledApp

/** Only decorate a caller-requested chooser. A local choice never issues a
 * grant or opens a stream. Allocate a slot only after explicit selection. */
internal object GuestShareChooser {
    const val SOURCE = "opengbox.share.source"
    const val SOURCE_INSTANCE = "opengbox.share.instance"
    const val INSTALLATION = "opengbox.share.installation"
    const val USER = "opengbox.share.user"
    const val PICKER = "opengbox.share.picker"

    private val supported = setOf(Intent.EXTRA_INTENT, Intent.EXTRA_TITLE, Intent.EXTRA_EXCLUDE_COMPONENTS)
    private const val WRITE_GRANTS = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION

    @JvmOverloads
    @Suppress("DEPRECATION")
    fun request(picker: Intent, context: Context? = null): Intent? {
        if (picker.action != Intent.ACTION_CHOOSER || picker.component != null || picker.`package` != null ||
            picker.data != null || picker.selector != null || picker.flags and WRITE_GRANTS != 0 ||
            picker.extras?.keySet()?.any { it !in supported } == true) return null
        val target = picker.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return null
        if (target.component != null || target.`package` != null || target.selector != null ||
            target.flags and WRITE_GRANTS != 0) return null
        if (target.hasExtra(Intent.EXTRA_STREAM)) {
            return target.takeIf { context != null && readableImages(context, picker, it) }
        }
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

    /** A flag is only a request. Check the actual Android read grant for
     * each content URI both on presentation and at the point of selection. */
    @Suppress("DEPRECATION")
    private fun readableImages(context: Context, picker: Intent, target: Intent): Boolean {
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (target.data != null || target.type?.startsWith("image/") != true ||
            target.flags and read == 0) return false
        val streams: List<*> = when (target.action) {
            Intent.ACTION_SEND -> listOf(target.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE -> target.getParcelableArrayListExtra<android.os.Parcelable>(Intent.EXTRA_STREAM)
                ?: return false
            else -> return false
        }
        if (streams.size !in 1..32) return false
        for (clip in listOfNotNull(target.clipData, picker.clipData)) {
            if (clip.itemCount != streams.size) return false
            for (i in streams.indices) {
                val item = clip.getItemAt(i)
                if (item.intent != null || item.uri != streams[i]) return false
            }
        }
        return streams.distinct().all { value ->
            val uri = value as? Uri ?: return@all false
            val authority = uri.authority ?: return@all false
            uri.scheme == "content" && authority.isNotBlank() && '@' !in authority &&
                uri.pathSegments.none { it == "." || it == ".." } &&
                context.checkUriPermission(uri, Process.myPid(), Process.myUid(), read) == PackageManager.PERMISSION_GRANTED
        }
    }

    @Suppress("DEPRECATION")
    fun candidates(
        pm: PackageManager, owner: InstalledApp, visible: Set<String>, picker: Intent, target: Intent,
    ): List<ResolveInfo> {
        if (pm !is GuestPackageManager) return emptyList()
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
        context: Context,
    ): Intent? {
        if (owner == null || picker.action != Intent.ACTION_CHOOSER) return null
        val matches = try {
            val target = request(picker, context) ?: return null
            candidates(pm, owner, packages, picker, target)
        } catch (_: RuntimeException) { return null }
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
