package com.tony.opengbox.core.engine.systemservice

import android.app.job.JobInfo
import android.content.*
import com.tony.opengbox.core.engine.reflect.HiddenApi
import java.lang.reflect.Proxy

/** GBox-style component rewrite before calling the actual host scheduler. */
internal object VirtualJobScheduler {
    fun install(context: Context) {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) ?: return
        wrap(context, scheduler)
        val sm = Class.forName("android.os.ServiceManager")
        @Suppress("UNCHECKED_CAST")
        val cache = HiddenApi.getStaticObject(sm, "sCache") as MutableMap<String, Any>
        val real = sm.getMethod("getService", String::class.java).invoke(null, "jobscheduler") as android.os.IBinder
        val stub = Class.forName("android.app.job.IJobScheduler\$Stub")
        val original = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, real)
        val iface = Class.forName("android.app.job.IJobScheduler")
        val proxy = createProxy(context, iface, original)
        cache["jobscheduler"] = object : android.os.Binder() {
            override fun queryLocalInterface(descriptor: String): android.os.IInterface? =
                if (descriptor == "android.app.job.IJobScheduler") proxy as android.os.IInterface else null
        }
    }
    fun wrap(context: Context, scheduler: Any) {
        val original = HiddenApi.getInstanceObject(scheduler, "mBinder") ?: return
        val iface = Class.forName("android.app.job.IJobScheduler")
        if (Proxy.isProxyClass(original.javaClass)) return
        val proxy = createProxy(context, iface, original)
        check(HiddenApi.setInstanceObject(scheduler, "mBinder", proxy))
    }
    private fun createProxy(context: Context, iface: Class<*>, original: Any): Any =
        Proxy.newProxyInstance(iface.classLoader, arrayOf(iface)) { _, method, args ->
            val values = args?.clone()
            val index = values?.indexOfFirst { it is JobInfo } ?: -1
            if (index >= 0) {
                val guest = values!![index] as JobInfo
                val hostPackage = context.applicationInfo.packageName
                if (guest.service.packageName != hostPackage) {
                    val app = requireNotNull(com.tony.opengbox.core.engine.client.GuestAppRuntime.processApp) {
                        "Missing scheduling guest"
                    }
                    val scheduler = context.getSystemService(android.app.job.JobScheduler::class.java)
                    values[index] = GuestJobScheduler(context, app.packageName, scheduler,
                        userId = app.userId, instanceId = app.instanceId,
                        installation = app.installationId).rewrite(guest)
                }
            }
            try { method.invoke(original, *(values ?: emptyArray())) }
            catch (error: java.lang.reflect.InvocationTargetException) { throw error.targetException }
        }
}
