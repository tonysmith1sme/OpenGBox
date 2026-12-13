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
    private val mapping = host.getSharedPreferences("container_jobs", Context.MODE_PRIVATE)
    private fun key(id: Int) = "$guestPackage/${namespace.orEmpty()}/$id"
    private fun hostId(id: Int): Int = synchronized(GuestJobScheduler::class.java) {
        val key = key(id)
        if (mapping.contains(key)) return@synchronized mapping.getInt(key, 0)
        val next = (mapping.all.values.filterIsInstance<Int>().maxOrNull() ?: 100000) + 1
        check(mapping.edit().putInt(key, next).commit())
        next
    }
    private fun rewrite(job: JobInfo): JobInfo {
        val extras = PersistableBundle(job.extras).apply {
            putString("opengbox.job.package", guestPackage)
            putString("opengbox.job.class", job.service.className)
            putInt("opengbox.job.id", job.id)
            putString("opengbox.job.namespace", namespace.orEmpty())
        }
        val builder = JobInfo.Builder(hostId(job.id), ComponentName(hostPackage, ContainerJobService::class.java.name))
            .setExtras(extras).setRequiresCharging(job.isRequireCharging)
            .setRequiresDeviceIdle(job.isRequireDeviceIdle)
            .setRequiresBatteryNotLow(job.isRequireBatteryNotLow)
            .setRequiresStorageNotLow(job.isRequireStorageNotLow)
        if (!job.isRequireDeviceIdle) builder.setBackoffCriteria(job.initialBackoffMillis, job.backoffPolicy)
        if (job.isPeriodic) builder.setPeriodic(job.intervalMillis, job.flexMillis)
        else {
            if (job.minLatencyMillis > 0) builder.setMinimumLatency(job.minLatencyMillis)
            if (job.maxExecutionDelayMillis > 0) builder.setOverrideDeadline(job.maxExecutionDelayMillis)
        }
        if (Build.VERSION.SDK_INT >= 28) job.requiredNetwork?.let { builder.setRequiredNetwork(it) }
        else builder.setRequiredNetworkType(job.networkType)
        if (Build.VERSION.SDK_INT >= 31 && job.isExpedited) builder.setExpedited(true)
        com.tony.opengbox.core.engine.logger.Logger.i("job submit guest=$guestPackage id=${job.id} host=${hostId(job.id)}")
        return builder.build()
    }
    override fun schedule(job: JobInfo): Int = delegate.schedule(rewrite(job))
    override fun enqueue(job: JobInfo, work: JobWorkItem): Int = delegate.enqueue(rewrite(job), work)
    override fun cancel(id: Int) = delegate.cancel(hostId(id))
    override fun cancelAll() {
        val prefix = "$guestPackage/${namespace.orEmpty()}/"
        mapping.all.filterKeys { it.startsWith(prefix) }.values.filterIsInstance<Int>().forEach(delegate::cancel)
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
        val extras = PersistableBundle(job.extras).apply {
            remove("opengbox.job.package"); remove("opengbox.job.class")
            remove("opengbox.job.id"); remove("opengbox.job.namespace")
        }
        val fields = com.tony.opengbox.core.engine.reflect.NativeFields
        fields.find(JobInfo::class.java, "jobId", "I").setInt(copy, job.extras.getInt("opengbox.job.id", job.id))
        fields.find(JobInfo::class.java, "service", "Landroid/content/ComponentName;")
            .set(copy, ComponentName(guestPackage, cls))
        fields.find(JobInfo::class.java, "extras", "Landroid/os/PersistableBundle;").set(copy, extras)
        return copy
    }
    override fun getAllPendingJobs(): List<JobInfo> = delegate.allPendingJobs.mapNotNull(::restore)
    override fun getPendingJob(id: Int): JobInfo? = delegate.getPendingJob(hostId(id))?.let(::restore)
    override fun forNamespace(namespace: String): JobScheduler = GuestJobScheduler(host, guestPackage,
        if (Build.VERSION.SDK_INT >= 34) delegate.forNamespace("opengbox.$guestPackage.$namespace") else delegate, namespace)
    override fun getNamespace(): String? = namespace
}
