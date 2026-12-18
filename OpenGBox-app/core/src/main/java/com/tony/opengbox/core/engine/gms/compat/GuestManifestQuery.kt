package com.tony.opengbox.core.engine.gms.compat

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Resources
import android.content.res.XmlResourceParser
import android.os.Build
import android.os.PatternMatcher
import com.tony.opengbox.core.engine.model.InstalledApp
import java.io.File
import org.xmlpull.v1.XmlPullParser

/** Resolve intents addressed to an installed container package. Android's
 * archive PackageInfo omits intent filters. Keep the parsed filters private
 * and ask the package manager for current enabled state on each query. */
internal object GuestManifestQuery {
    enum class Kind { ACTIVITY, RECEIVER, SERVICE }
    private data class Entry(val kind: Kind, val name: String, val filter: IntentFilter)
    private data class Key(val owner: String, val version: Long, val installed: Long, val paths: List<Triple<String, Long, Long>>)
    private data class Hit(val name: String, val filter: IntentFilter?, val match: Int, val default: Boolean)
    private const val ANDROID = "http://schemas.android.com/apk/res/android"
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
        if (selected.`package` != null && selected.`package` != pkg) return emptyList()
        val hits = if (explicit != null) listOf(Hit(explicit.className, null, 0, false))
        else entries(base, app).asSequence().filter { it.kind == kind }.mapNotNull { entry ->
            val filter = entry.filter
            val default = filter.hasCategory(Intent.CATEGORY_DEFAULT)
            if (!default && flags and PackageManager.MATCH_DEFAULT_ONLY != 0) return@mapNotNull null
            val match = filter.match(selected.action, selected.type, selected.scheme, selected.data,
                selected.categories, "OpenGBox")
            if (match < 0) null else Hit(entry.name, filter, match, default)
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
                }
                val component = info.activityInfo ?: info.serviceInfo
                if (state.callerPackage != pkg && !component.exported) return@mapNotNull null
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
        val files = (listOf(app.apkPath) + app.splits).map { File(it) }
        val key = Key(app.processKey, app.versionCode, app.installedAt,
            files.map { Triple(it.absolutePath, it.length(), it.lastModified()) })
        synchronized(manifests) { manifests[key]?.let { return it } }
        var complete = true
        val all = files.flatMap { file ->
            try {
                val info = ApplicationInfo().apply {
                    packageName = app.packageName
                    sourceDir = file.absolutePath
                    publicSourceDir = sourceDir
                }
                val res = base.getResourcesForApplication(info)
                res.assets.openXmlResourceParser("AndroidManifest.xml").use { parse(res, it, app.packageName) }
            } catch (_: Exception) {
                complete = false
                emptyList()
            }
        }
        if (complete) synchronized(manifests) { manifests[key] = all }
        return all
    }

    private fun parse(resources: Resources, parser: XmlResourceParser, pkg: String): List<Entry> {
        val result = mutableListOf<Entry>()
        var kind: Kind? = null
        var application = false
        var name: String? = null
        var filter: IntentFilter? = null
        fun attr(key: String): String? {
            val raw = parser.getAttributeValue(ANDROID, key) ?: return null
            val id = parser.getAttributeResourceValue(ANDROID, key, 0)
            return if (id == 0) raw else resources.getString(id)
        }
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_DOCUMENT) break
            val tag = parser.name
            val depth = parser.depth
            if (event == XmlPullParser.END_TAG) {
                when (depth) {
                    2 -> application = false
                    3 -> { kind = null; name = null }
                    4 -> {
                        val entry = filter
                        if (kind != null && name != null && entry != null && entry.countActions() > 0) {
                            result.add(Entry(kind, name, entry))
                        }
                        filter = null
                    }
                }
                continue
            }
            if (event != XmlPullParser.START_TAG) continue
            when {
                depth == 1 -> require(tag == "manifest" && parser.getAttributeValue(null, "package") == pkg)
                depth == 2 -> application = tag == "application"
                depth == 3 && application -> {
                    kind = when (tag) {
                        "activity", "activity-alias" -> Kind.ACTIVITY
                        "receiver" -> Kind.RECEIVER
                        "service" -> Kind.SERVICE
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
                    filter = IntentFilter().apply { priority = parser.getAttributeIntValue(ANDROID, "priority", 0) }
                }
                depth == 5 -> {
                    val active = filter ?: continue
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
