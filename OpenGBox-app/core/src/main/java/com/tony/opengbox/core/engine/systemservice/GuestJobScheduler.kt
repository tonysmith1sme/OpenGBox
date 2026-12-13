package com.tony.opengbox.core.engine.systemservice

import android.app.job.*
import android.content.*
import android.os.*

/** Explicit guest-facing manager: avoids hidden JobSchedulerImpl field caches. */
internal class GuestJobScheduler(
    private val host: Context,
    private val guestPackage: String,
    private val delegate: JobScheduler,
    private val namespace: String? = null,
) : JobScheduler() {
    private val hostPackage = host.applicationInfo.packageName
    private val mapping = JobIdStore.get(host)
    private fun key(id: Int) = "$guestPackage/${namespace.orEmpty()}/$id"
    private fun hostId(id: Int): Int = mapping.allocate(key(id))
    private fun rewrite(job: JobInfo): JobInfo {
        if (job.service.packageName != guestPackage) {
            throw SecurityException("Job service must belong to the scheduling guest")
        }
        val extras = PersistableBundle(job.extras).apply {
            putString("opengbox.job.package", guestPackage)
            putString("opengbox.job.class", job.service.className)
            putInt("opengbox.job.id", job.id)
            putString("opengbox.job.namespace", namespace.orEmpty())
        }
        val parcel = Parcel.obtain()
        val copy = try {
            job.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            JobInfo.CREATOR.createFromParcel(parcel)
        } finally { parcel.recycle() }
        val fields = com.tony.opengbox.core.engine.reflect.NativeFields
        fields.find(JobInfo::class.java, "jobId", "I").setInt(copy, hostId(job.id))
        fields.find(JobInfo::class.java, "service", "Landroid/content/ComponentName;")
            .set(copy, ComponentName(hostPackage, ContainerJobService::class.java.name))
        fields.find(JobInfo::class.java, "extras", "Landroid/os/PersistableBundle;").set(copy, extras)
        return copy
    }
    override fun schedule(job: JobInfo): Int = delegate.schedule(rewrite(job))
    override fun enqueue(job: JobInfo, work: JobWorkItem): Int = delegate.enqueue(rewrite(job), work)
    override fun cancel(id: Int) {
        mapping.find(key(id))?.let(delegate::cancel)
    }
    override fun cancelAll() {
        val prefix = "$guestPackage/${namespace.orEmpty()}/"
        mapping.ids(prefix).forEach(delegate::cancel)
    }
    private fun restore(job: JobInfo): JobInfo? {
        if (job.extras.getString("opengbox.job.package") != guestPackage ||
            job.extras.getString("opengbox.job.namespace", "") != namespace.orEmpty()) return null
        val cls = job.extras.getString("opengbox.job.class") ?: return null
        val parcel = Parcel.obtain()
        val copy = try {
            job.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            JobInfo.CREATOR.createFromParcel(parcel)
        } finally { parcel.recycle() }
        val extras = JobRoutingExtras.guestCopy(job.extras)
        val fields = com.tony.opengbox.core.engine.reflect.NativeFields
        fields.find(JobInfo::class.java, "jobId", "I").setInt(copy, job.extras.getInt("opengbox.job.id", job.id))
        fields.find(JobInfo::class.java, "service", "Landroid/content/ComponentName;")
            .set(copy, ComponentName(guestPackage, cls))
        fields.find(JobInfo::class.java, "extras", "Landroid/os/PersistableBundle;").set(copy, extras)
        return copy
    }
    override fun getAllPendingJobs(): List<JobInfo> = delegate.allPendingJobs.mapNotNull(::restore)
    override fun getPendingJob(id: Int): JobInfo? =
        mapping.find(key(id))?.let { delegate.getPendingJob(it) }?.let(::restore)
    override fun forNamespace(namespace: String): JobScheduler = GuestJobScheduler(host, guestPackage,
        if (Build.VERSION.SDK_INT >= 34) delegate.forNamespace("opengbox.$guestPackage.$namespace") else delegate, namespace)
    override fun getNamespace(): String? = namespace
}
