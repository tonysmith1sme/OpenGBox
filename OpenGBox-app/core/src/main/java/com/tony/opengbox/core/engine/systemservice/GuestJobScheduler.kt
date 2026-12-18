package com.tony.opengbox.core.engine.systemservice

import android.app.job.*
import android.content.*
import android.os.*

/** Explicit guest-facing manager: avoids hidden JobSchedulerImpl field caches. */
internal class GuestJobScheduler @JvmOverloads constructor(
    private val host: Context,
    private val guestPackage: String,
    private val delegate: JobScheduler,
    private val namespace: String? = null,
    private val userId: Int = 0,
    private val instanceId: Int = 1,
) : JobScheduler() {
    private val hostPackage = host.applicationInfo.packageName
    private val mapping = JobIdStore.get(host)
    private val scope = JobScope(guestPackage, userId, instanceId, namespace)
    private fun hostId(id: Int): Int = mapping.allocate(scope.key(id))
    private fun rewrite(job: JobInfo): JobInfo {
        if (job.service.packageName != guestPackage) {
            throw SecurityException("Job service must belong to the scheduling guest")
        }
        val extras = JobRoutingExtras.wrap(scope, job.service.className, job.id, job.extras)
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
        mapping.find(scope.key(id))?.let(delegate::cancel)
    }
    override fun cancelAll() {
        mapping.ids(scope).forEach(delegate::cancel)
    }
    private fun restore(job: JobInfo): JobInfo? {
        if (job.service != ComponentName(hostPackage, ContainerJobService::class.java.name) ||
            JobRoutingExtras.scope(job.extras) != scope) return null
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
        mapping.find(scope.key(id))?.let { delegate.getPendingJob(it) }?.let(::restore)
    override fun forNamespace(namespace: String): JobScheduler {
        val name = namespace.trim()
        require(name.isNotEmpty()) { "Job namespace must not be empty" }
        val scheduler = if (Build.VERSION.SDK_INT >= 34) delegate.forNamespace(scope.hostNamespace(name)) else delegate
        return GuestJobScheduler(host, guestPackage, scheduler, name, userId, instanceId)
    }
    override fun getNamespace(): String? = namespace
}
