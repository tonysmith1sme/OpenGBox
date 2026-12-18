package com.tony.opengbox.core.engine.server.virtualservice

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.IInterface
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.gms.compat.GoogleProviderScope
import com.tony.opengbox.core.engine.gms.compat.GuestPackageManager
import com.tony.opengbox.core.engine.model.InstalledApp
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

/**
 * Android owns observer lifetime, descendant matching and delivery. Only
 * addresses belonging to a visible guest are mapped to a private authority.
 * The real provider and unrelated system observers are left untouched.
 */
internal class GuestContentChanges private constructor(
    private val host: Context, app: InstalledApp, private val pm: GuestPackageManager,
) {
    private val state = ContainerEngine.get(host).gmsPackageState().forCaller(app)
    private val resolver = host.contentResolver
    private val endpoint = host.packageName + ".guestchanges"
    private val relays = ConcurrentHashMap<IBinder, Relay>()

    private data class Address(val source: String, val prefix: String, val mapped: Uri)

    private fun guestOnly(uri: Uri) =
        uri.scheme == "content" && GoogleProviderScope.isGuestOnly(uri.authority, state)

    private fun address(uri: Uri): Address? {
        val authority = uri.authority ?: return null
        if (uri.scheme != "content" || authority == endpoint || '@' in authority ||
            uri.encodedAuthority != authority || authority.startsWith(host.packageName + ".stub.")) return null
        val declared = ContainerProviderIndex.declared(host.packageManager, state.visibleApps, authority) ?: return null
        val owner = state.installed(declared.packageName) ?: throw SecurityException("Removed provider")
        val current = try {
            pm.getProviderInfo(ComponentName(owner.packageName, declared.name), 0)
        } catch (_: PackageManager.NameNotFoundException) {
            throw SecurityException("Unavailable provider")
        }
        if (current.authority != declared.authority || !current.enabled || !current.applicationInfo.enabled ||
            (state.callerPackage != owner.packageName && (!current.exported ||
                !current.readPermission.isNullOrEmpty() || !current.writePermission.isNullOrEmpty() ||
                !current.pathPermissions.isNullOrEmpty()))) throw SecurityException("Restricted provider")
        val source = "content://$authority"
        val prefix = Uri.Builder().scheme("content").authority(endpoint)
            .appendPath(owner.processKey).appendPath(owner.installationId.ifEmpty { "legacy" })
            .appendPath(authority).build().toString()
        return Address(source, prefix, Uri.parse(prefix + uri.toString().removePrefix(source)))
    }

    /** Keep the framework's callback transport local. It owns the caller's
     * Handler and detaches the delegate as soon as unregister is requested. */
    private class Relay(private val observer: IInterface, private val user: Int) : ContentObserver(null) {
        val prefixes = ConcurrentHashMap<String, String>()
        val notifySelf = ThreadLocal<Boolean>()
        private val deliver = observer.javaClass.getMethod(
            "onChange", Boolean::class.javaPrimitiveType, Uri::class.java, Int::class.javaPrimitiveType,
        ).apply { isAccessible = true }

        override fun deliverSelfNotifications() = notifySelf.get() == true
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            val value = uri?.toString() ?: return
            val match = prefixes.entries.firstOrNull { (prefix, _) ->
                value.startsWith(prefix) && (value.length == prefix.length || value[prefix.length] in "/?#")
            } ?: return
            val original = Uri.parse(match.value + value.substring(match.key.length))
            deliver.invoke(observer, selfChange, original, user)
        }
    }

    private fun invoke(service: Any, method: Method, args: Array<out Any?>): Any? {
        fun forward(values: Array<out Any?> = args): Any? = try {
            method.invoke(service, *values)
        } catch (e: InvocationTargetException) { throw e.targetException }

        when (method.name) {
            "registerContentObserver" -> {
                val uri = args.getOrNull(0) as? Uri ?: return forward()
                val mapped = address(uri) ?: return if (guestOnly(uri)) null else forward()
                val tree = args.getOrNull(1) as? Boolean ?: return forward()
                val observer = args.getOrNull(2) as? IInterface ?: return forward()
                val user = args.getOrNull(3) as? Int ?: return forward()
                if (user != android.os.Process.myUserHandle().hashCode()) return forward()
                val key = observer.asBinder()
                synchronized(relays) {
                    val relay = relays.computeIfAbsent(key) { Relay(observer, user) }
                    val added = relay.prefixes.putIfAbsent(mapped.prefix, mapped.source) == null
                    try {
                        resolver.registerContentObserver(mapped.mapped, tree, relay)
                    } catch (failure: Throwable) {
                        if (added) relay.prefixes.remove(mapped.prefix)
                        if (relay.prefixes.isEmpty()) relays.remove(key)
                        throw failure
                    }
                }
                return null
            }
            "unregisterContentObserver" -> {
                val key = (args.firstOrNull() as? IInterface)?.asBinder() ?: return forward()
                synchronized(relays) { relays.remove(key) }?.let { resolver.unregisterContentObserver(it) }
                // The same observer can also be registered for system URIs.
                return forward()
            }
            "notifyChange" -> {
                val values = when (val value = args.firstOrNull()) {
                    is Uri -> listOf(value)
                    is Array<*> -> value.filterIsInstance<Uri>().takeIf { it.size == value.size } ?: return forward()
                    else -> return forward()
                }
                val self = args.getOrNull(2) as? Boolean ?: return forward()
                val flags = args.getOrNull(3) as? Int ?: return forward()
                val user = args.getOrNull(4) as? Int ?: return forward()
                if (user != android.os.Process.myUserHandle().hashCode()) return forward()
                val mapped = ArrayList<Uri>()
                val remaining = ArrayList<Uri>()
                for (value in values) {
                    val addr = address(value)
                    if (addr != null) mapped.add(addr.mapped)
                    else if (!guestOnly(value)) remaining.add(value)
                }
                if (remaining.size == values.size) return forward()
                if (mapped.isEmpty() && remaining.isEmpty()) return null
                val relay = (args[1] as? IInterface)?.let { relays[it.asBinder()] }
                val localFlags = flags and ContentResolver.NOTIFY_SYNC_TO_NETWORK.inv()
                relay?.notifySelf?.set(self)
                try {
                    if (Build.VERSION.SDK_INT >= 30 && mapped.isNotEmpty()) resolver.notifyChange(mapped, relay, localFlags)
                    else mapped.forEach { resolver.notifyChange(it, relay, localFlags) }
                } finally { relay?.notifySelf?.remove() }
                if (remaining.isEmpty()) return null
                return forward(Array<Any?>(args.size) { if (it == 0) remaining.toTypedArray() else args[it] })
            }
            else -> return forward()
        }
    }

    companion object {
        private var installed = false
        @Synchronized fun install(host: Context, app: InstalledApp, pm: GuestPackageManager) {
            if (installed) return
            val field = ContentResolver::class.java.getDeclaredField("sContentService").apply { isAccessible = true }
            if (field.get(null) == null) {
                val local = object : ContentObserver(null) {}
                val root = Uri.parse("content://${host.packageName}.guestchanges")
                host.contentResolver.registerContentObserver(root, false, local)
                host.contentResolver.unregisterContentObserver(local)
            }
            val real = requireNotNull(field.get(null))
            val bridge = GuestContentChanges(host, app, pm)
            val adapted = Proxy.newProxyInstance(GuestContentChanges::class.java.classLoader, arrayOf(field.type)) {
                    _, method, args -> bridge.invoke(real, method, args.orEmpty())
            }
            field.set(null, adapted)
            installed = true
        }
    }
}
