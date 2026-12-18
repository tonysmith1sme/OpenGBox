package com.tony.opengbox.core.engine.gms.compat

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.PatternMatcher
import com.tony.opengbox.core.engine.client.GuestApkFiles
import com.tony.opengbox.core.engine.model.InstalledApp
import com.tony.opengbox.core.installer.BinaryManifestXml
import java.io.File

/** Resolve intents addressed to an installed container package. Android's
 * archive PackageInfo omits intent filters. Keep the parsed filters private
 * and ask the package manager for current enabled state on each query. */
internal object GuestManifestQuery {
    enum class Kind { ACTIVITY, RECEIVER, SERVICE, PROVIDER }
    private data class Presentation(val labelRes: Int, val label: String?, val icon: Int)
    private data class Entry(val kind: Kind, val name: String, val filter: IntentFilter, val display: Presentation)
    private data class Key(val owner: String, val version: Long, val installed: Long, val paths: List<GuestApkFiles.Stamp>)
    private data class Hit(val name: String, val filter: IntentFilter?, val match: Int, val default: Boolean,
        val display: Presentation? = null)
    private val manifests = object : LinkedHashMap<Key, List<Entry>>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, List<Entry>>?) = size > 24
    }

    /** Null means a system query. An empty list for a container target must
     * not fall through to a second installation of that package on the device. */
    @JvmStatic
    fun query(
        guest: PackageManager, base: PackageManager, state: GmsPackageState,
        intent: Intent, flags: Int, kind: Kind,
    ): List<ResolveInfo>? {
        val selected = if (intent.component == null) intent.selector ?: intent else intent
        val explicit = selected.component
        val pkg = explicit?.packageName ?: selected.`package` ?: return null
        val app = state.installed(pkg) ?: return null
        if (flags and PackageManager.MATCH_SYSTEM_ONLY != 0) return emptyList()
        if (selected.`package` != null && selected.`package` != pkg) return emptyList()
        val hits = if (explicit != null) listOf(Hit(explicit.className, null, 0, false))
        else entries(base, app).asSequence().filter { it.kind == kind }.mapNotNull { entry ->
            val filter = entry.filter
            val default = filter.hasCategory(Intent.CATEGORY_DEFAULT)
            if (!default && flags and PackageManager.MATCH_DEFAULT_ONLY != 0) return@mapNotNull null
            val match = filter.match(selected.action, selected.type, selected.scheme, selected.data,
                selected.categories, "OpenGBox")
            if (match < 0) null else Hit(entry.name, filter, match, default, entry.display)
        }.sortedWith(compareByDescending<Hit> { it.filter?.priority ?: 0 }
            .thenByDescending { it.default }.thenByDescending { it.match })
            .distinctBy { it.name }.toList()
        return hits.mapNotNull { hit ->
            val cn = ComponentName(pkg, hit.name)
            try {
                val info = ResolveInfo()
                when (kind) {
                    Kind.ACTIVITY -> info.activityInfo = guest.getActivityInfo(cn, flags)
                    Kind.RECEIVER -> info.activityInfo = guest.getReceiverInfo(cn, flags)
                    Kind.SERVICE -> info.serviceInfo = guest.getServiceInfo(cn, flags)
                    Kind.PROVIDER -> info.providerInfo = guest.getProviderInfo(cn, flags)
                }
                val component = info.activityInfo ?: info.serviceInfo ?: info.providerInfo
                if (state.callerPackage != pkg && !component.exported) return@mapNotNull null
                hit.display?.let {
                    info.labelRes = it.labelRes
                    info.nonLocalizedLabel = it.label
                    info.icon = it.icon
                }
                info.priority = hit.filter?.priority ?: 0
                info.match = hit.match
                info.isDefault = hit.default
                if (flags and PackageManager.GET_RESOLVED_FILTER != 0) {
                    info.filter = hit.filter?.let { IntentFilter(it) }
                }
                info
            } catch (_: PackageManager.NameNotFoundException) { null }
        }
    }

    private fun entries(base: PackageManager, app: InstalledApp): List<Entry> {
        val stamps = GuestApkFiles.stamps(app) ?: return emptyList()
        val files = stamps.map { File(it.path) }
        val key = Key(app.processKey, app.versionCode, app.installedAt, stamps)
        synchronized(manifests) { manifests[key]?.let { return it } }
        val resources by lazy {
            base.getResourcesForApplication(ApplicationInfo().apply {
                packageName = app.packageName
                sourceDir = app.apkPath
                publicSourceDir = sourceDir
                splitSourceDirs = app.splits.toTypedArray()
                splitPublicSourceDirs = splitSourceDirs
            })
        }
        var complete = true
        val all = files.flatMap { file ->
            try {
                parse(file, app.packageName) { id -> resources.getString(id) }
            } catch (_: Exception) {
                complete = false
                emptyList()
            }
        }
        if (complete && GuestApkFiles.stamps(app) == stamps) synchronized(manifests) { manifests[key] = all }
        return all
    }

    private fun parse(file: File, pkg: String, resolve: (Int) -> String): List<Entry> {
        val result = mutableListOf<Entry>()
        var kind: Kind? = null
        var application = false
        var name: String? = null
        var filter: IntentFilter? = null
        var display = Presentation(0, null, 0)
        BinaryManifestXml.visit(file) { start, depth, tag, attrs ->
            fun attr(key: String): String? = attrs.android(key, resolve)
            if (!start) {
                when (depth) {
                    2 -> application = false
                    3 -> { kind = null; name = null }
                    4 -> {
                        val entry = filter
                        val type = kind
                        val component = name
                        if (type != null && component != null && entry != null && entry.countActions() > 0) {
                            result.add(Entry(type, component, entry, display))
                        }
                        filter = null
                    }
                }
                return@visit
            }
            when {
                depth == 1 -> require(tag == "manifest" && attrs.plain("package") == pkg)
                depth == 2 -> application = tag == "application"
                depth == 3 && application -> {
                    kind = when (tag) {
                        "activity", "activity-alias" -> Kind.ACTIVITY
                        "receiver" -> Kind.RECEIVER
                        "service" -> Kind.SERVICE
                        "provider" -> Kind.PROVIDER
                        else -> null
                    }
                    if (kind != null) name = attr("name")?.let {
                        when {
                            it.startsWith('.') -> pkg + it
                            '.' !in it -> "$pkg.$it"
                            else -> it
                        }
                    }
                }
                depth == 4 && kind != null && tag == "intent-filter" -> {
                    val resource = attrs.androidResourceId("label")
                    display = Presentation(resource, if (resource == 0) attr("label") else null,
                        attrs.androidResourceId("icon"))
                    filter = IntentFilter().apply { priority = attr("priority")?.toIntOrNull() ?: 0 }
                }
                depth == 5 -> {
                    val active = filter ?: return@visit
                    // Never turn malformed data constraints into an action-only match.
                    try {
                        when (tag) {
                            "action" -> active.addAction(requireNotNull(attr("name")))
                            "category" -> active.addCategory(requireNotNull(attr("name")))
                            "data" -> addData(active, ::attr)
                            else -> filter = null
                        }
                    } catch (_: Exception) { filter = null }
                }
            }
        }
        return result
    }

    private fun addData(filter: IntentFilter, attr: (String) -> String?) {
        require(attr("mimeGroup") == null)
        attr("mimeType")?.let(filter::addDataType)
        attr("scheme")?.let(filter::addDataScheme)
        val host = attr("host")
        val port = attr("port")
        require(host != null || port == null)
        if (host != null) filter.addDataAuthority(host, port)
        fun patterns(name: String, add: (String, Int) -> Unit) {
            attr(name)?.let { add(it, PatternMatcher.PATTERN_LITERAL) }
            attr(name + "Prefix")?.let { add(it, PatternMatcher.PATTERN_PREFIX) }
            attr(name + "Pattern")?.let { add(it, PatternMatcher.PATTERN_SIMPLE_GLOB) }
            attr(name + "AdvancedPattern")?.let { add(it, PatternMatcher.PATTERN_ADVANCED_GLOB) }
            attr(name + "Suffix")?.let {
                require(Build.VERSION.SDK_INT >= 31)
                add(it, PatternMatcher.PATTERN_SUFFIX)
            }
        }
        patterns("path", filter::addDataPath)
        patterns("ssp", filter::addDataSchemeSpecificPart)
        attr("schemeSpecificPart")?.let { filter.addDataSchemeSpecificPart(it, PatternMatcher.PATTERN_LITERAL) }
    }
}
