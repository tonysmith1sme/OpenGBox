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
    private val root: JobScheduler = delegate,
    private val installation: String =
        com.tony.opengbox.core.ContainerEngine.get(host).registry.find(guestPackage, instanceId)?.installationId.orEmpty(),
) : JobSchedulerApi37() {
    private val hostPackage = host.applicationInfo.packageName
    private val mapping = JobIdStore.get(host)
    private val scope = JobScope(guestPackage, userId, instanceId, namespace)
    private fun hostId(id: Int): Int = mapping.allocate(scope.key(id))
    internal fun rewrite(job: JobInfo): JobInfo {
        if (job.service.packageName != guestPackage) {
            throw SecurityException("Job service must belong to the scheduling guest")
        }
        if (!JobServiceRoute.eligible(host, scope, job.service.className, installation)) {
            throw IllegalArgumentException("Job needs a declared service with BIND_JOB_SERVICE")
        }
        val extras = JobRoutingExtras.wrap(scope, job.service.className, job.id, job.extras, installation)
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
        mapping.find(scope.key(id))?.let { mapped ->
            val job = delegate.getPendingJob(mapped) ?: return
            if (belongsTo(job, scope)) delegate.cancel(mapped)
        }
    }
    override fun cancelAll() {
        for (job in delegate.allPendingJobs) {
            if (belongsTo(job, scope)) delegate.cancel(job.id)
        }
    }
    private fun belongsTo(job: JobInfo, expected: JobScope): Boolean =
        job.service == ComponentName(hostPackage, ContainerJobService::class.java.name) &&
            JobRoutingExtras.scope(job.extras) == expected &&
            JobRoutingExtras.installation(job.extras) == installation &&
            job.extras.containsKey("opengbox.job.id") &&
            mapping.find(expected.key(job.extras.getInt("opengbox.job.id"))) == job.id

    private fun restore(job: JobInfo, expected: JobScope = scope): JobInfo? {
        if (!belongsTo(job, expected)) return null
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
    override fun getAllPendingJobs(): List<JobInfo> = delegate.allPendingJobs.mapNotNull { restore(it) }
    override fun getPendingJob(id: Int): JobInfo? =
        mapping.find(scope.key(id))?.let { delegate.getPendingJob(it) }?.let { restore(it) }
    override fun forNamespace(namespace: String): JobScheduler {
        val name = namespace.trim()
        require(name.isNotEmpty()) { "Job namespace must not be empty" }
        val scheduler = if (Build.VERSION.SDK_INT >= 34) root.forNamespace(scope.hostNamespace(name)) else root
        return GuestJobScheduler(host, guestPackage, scheduler, name, userId, instanceId, root, installation)
    }
    override fun getNamespace(): String? = namespace

    /** The platform uses a null key for the default namespace. Only trust
     * entries if both the host namespace and the embedded owner match. */
    private fun forEachOwnedJob(block: (JobScope, JobInfo) -> Unit) {
        val all: Map<String?, List<JobInfo>> = if (Build.VERSION.SDK_INT >= 34) {
            root.pendingJobsInAllNamespaces.entries.associate { it.key to it.value }
        } else mapOf(null to root.allPendingJobs)
        val proxy = ComponentName(hostPackage, ContainerJobService::class.java.name)
        for ((name, jobs) in all) for (job in jobs) {
            if (job.service != proxy) continue
            val owner = JobRoutingExtras.scope(job.extras) ?: continue
            if (owner.owner != scope.owner) continue
            if (Build.VERSION.SDK_INT >= 34 && owner.namespace?.let(scope::hostNamespace) != name) continue
            if (!belongsTo(job, owner)) continue
            block(owner, job)
        }
    }

    override fun getPendingJobsInAllNamespaces(): Map<String?, List<JobInfo>> {
        val grouped = linkedMapOf<String?, MutableList<JobInfo>>()
        forEachOwnedJob { owner, job ->
            restore(job, owner)?.let { grouped.getOrPut(owner.namespace) { mutableListOf() }.add(it) }
        }
        return grouped
    }

    override fun cancelInAllNamespaces() {
        forEachOwnedJob { owner, job ->
            val scheduler = if (Build.VERSION.SDK_INT >= 34 && owner.namespace != null) {
                root.forNamespace(scope.hostNamespace(owner.namespace))
            } else root
            scheduler.cancel(job.id)
        }
    }

    override fun canRunUserInitiatedJobs(): Boolean =
        Build.VERSION.SDK_INT >= 34 && delegate.canRunUserInitiatedJobs()

    private fun pendingSystemId(jobId: Int): Int? {
        val mapped = mapping.find(scope.key(jobId)) ?: return null
        val pending = delegate.getPendingJob(mapped) ?: return null
        return mapped.takeIf { belongsTo(pending, scope) }
    }

    @Suppress("DEPRECATION")
    override fun getPendingJobReason(jobId: Int): Int {
        val assigned = pendingSystemId(jobId) ?: return PENDING_JOB_REASON_INVALID_JOB_ID
        return if (Build.VERSION.SDK_INT >= 34) delegate.getPendingJobReason(assigned)
            else PENDING_JOB_REASON_UNDEFINED
    }

    override fun getPendingJobReasons(jobId: Int): IntArray {
        val assigned = pendingSystemId(jobId) ?: return intArrayOf(PENDING_JOB_REASON_INVALID_JOB_ID)
        return if (Build.VERSION.SDK_INT >= 36) delegate.getPendingJobReasons(assigned)
            else intArrayOf(getPendingJobReason(jobId))
    }

    override fun getPendingJobReasonsHistory(jobId: Int): List<PendingJobReasonsInfo> {
        val assigned = pendingSystemId(jobId) ?: return emptyList()
        return if (Build.VERSION.SDK_INT >= 36) delegate.getPendingJobReasonsHistory(assigned) else emptyList()
    }

    override fun getPendingJobReasonStats(jobId: Int): Map<Int, java.time.Duration> {
        val assigned = pendingSystemId(jobId) ?: return emptyMap()
        return if (Build.VERSION.SDK_INT >= 37) queryStats(delegate, assigned) else emptyMap()
    }
}
