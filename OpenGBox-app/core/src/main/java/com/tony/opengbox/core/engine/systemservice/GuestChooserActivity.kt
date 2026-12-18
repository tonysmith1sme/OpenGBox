package com.tony.opengbox.core.engine.systemservice

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ResolveInfo
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.R
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import com.tony.opengbox.core.engine.model.InstalledApp

/** A local choice does not require publishing the guest or its components to
 * Android. The system option forwards the caller's original chooser unchanged. */
class GuestChooserActivity : Activity() {
    private val engine by lazy { ContainerEngine.get(this) }
    private var dialog: AlertDialog? = null

    private data class Choice(val app: InstalledApp, val component: ComponentName, val label: String)
    private data class Options(
        val owner: InstalledApp, val pm: GuestPackageManager, val picker: Intent, val entries: List<Choice>,
    )

    @Suppress("DEPRECATION")
    private fun options(): Options {
        val owner = requireNotNull(engine.registry.find(requireNotNull(intent.getStringExtra(GuestShareChooser.SOURCE)),
            intent.getIntExtra(GuestShareChooser.SOURCE_INSTANCE, 0)))
        require(owner.userId == engine.settings.currentUserId && owner.userId == intent.getIntExtra(GuestShareChooser.USER, -1))
        require(owner.installationId == intent.getStringExtra(GuestShareChooser.INSTALLATION))
        val picker = requireNotNull(intent.getParcelableExtra<Intent>(GuestShareChooser.PICKER))
        requireNotNull(GuestShareChooser.request(picker))
        val state = engine.gmsPackageState().forCaller(owner)
        val apps = state.visibleApps.associateBy { it.packageName }
        val pm = GuestPackageManager(packageManager, state, owner.virtualUid,
            engine.paths.componentStateDir(owner.userId, owner.instanceId))
        val matches = GuestShareChooser.candidates(pm, owner, apps.keys, picker)
        val entries = matches.mapNotNull { match ->
            val info = match.activityInfo
            val app = apps[info.packageName] ?: return@mapNotNull null
            Choice(app, ComponentName(info.packageName, info.name), label(match, app))
        }.sortedWith(compareBy({ it.label.lowercase() }, { it.component.flattenToString() }))
        return Options(owner, pm, picker, entries)
    }

    private fun label(match: ResolveInfo, app: InstalledApp): String {
        val name = match.nonLocalizedLabel ?: match.activityInfo.nonLocalizedLabel
        val text = name?.toString()?.takeIf { it.isNotBlank() } ?: app.displayLabel
        return text.replace(Regex("[\\p{Cc}\\p{Cf}]"), " ").trim().take(80).ifEmpty { app.packageName }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val options = try { options() } catch (_: Exception) { finish(); return }
        if (options.entries.isEmpty()) { finish(); return }
        val builder = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        val adapter = object : ArrayAdapter<Choice>(builder.context, android.R.layout.simple_list_item_2, options.entries) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: layoutInflater.cloneInContext(context)
                    .inflate(android.R.layout.simple_list_item_2, parent, false)
                val choice = options.entries[position]
                val many = options.entries.count { it.app.packageName == choice.app.packageName } > 1
                val suffix = if (many) " · " + choice.component.shortClassName else ""
                row.findViewById<TextView>(android.R.id.text1).apply {
                    text = choice.label
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                row.findViewById<TextView>(android.R.id.text2).apply {
                    text = choice.app.packageName + (if (choice.app.instanceId > 1) " (#${choice.app.instanceId})" else "") + suffix
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                return row
            }
        }
        val sharing = GuestShareChooser.request(options.picker)?.action == Intent.ACTION_SEND
        dialog = builder.setTitle(if (sharing) R.string.guest_share_to else R.string.guest_open_with)
            .setAdapter(adapter) { _, index -> select(options.entries[index]) }
            .setPositiveButton(R.string.guest_system_choices) { _, _ -> select(null) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }.show()
    }

    private fun select(choice: Choice?) {
        if (isFinishing) return
        try {
            // Revalidate both ends. A package or feature can disappear while the dialog is visible.
            val current = options()
            val page = if (choice == null) current.picker else {
                val target = current.entries.single {
                    it.component == choice.component && it.app.instanceId == choice.app.instanceId &&
                        it.app.installationId == choice.app.installationId
                }
                val route = requireNotNull(engine.guestDestination(target.app.packageName, current.owner))
                check(route.instance == target.app.instanceId && route.installation == target.app.installationId)
                val original = Intent(requireNotNull(GuestShareChooser.request(current.picker)))
                    .setComponent(target.component)
                GuestActivityLaunch.wrap(original, packageName, route, current.pm, engine.settings.activityThreadHosting)
            }
            if (callingActivity != null) page.addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
            startActivity(page)
        } catch (_: Exception) {
            Toast.makeText(this, R.string.guest_choice_unavailable, Toast.LENGTH_SHORT).show()
        } finally { finish() }
    }

    override fun onDestroy() {
        dialog?.dismiss()
        dialog = null
        super.onDestroy()
    }
}
