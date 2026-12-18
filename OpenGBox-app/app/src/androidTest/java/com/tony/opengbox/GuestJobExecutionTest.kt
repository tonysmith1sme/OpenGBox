package com.tony.opengbox

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.tony.opengbox.core.ContainerEngine
import com.tony.opengbox.core.engine.model.InstalledApp
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class GuestJobExecutionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val engine = ContainerEngine.get(context)
    private val host = context.getSystemService(JobScheduler::class.java)
    private val pkg = "com.tony.opengbox.probe"
    private val component = ComponentName(pkg, "$pkg.ProbeJobService")
    private val id = 19472

    private fun scheduler(app: InstalledApp) = Class.forName(
        "com.tony.opengbox.core.engine.systemservice.GuestJobScheduler",
    ).getDeclaredConstructor(Context::class.java, String::class.java, JobScheduler::class.java,
        String::class.java, Integer.TYPE, Integer.TYPE)
        .newInstance(context, pkg, host, null, app.userId, app.instanceId) as JobScheduler

    private fun schedule(target: JobScheduler, marker: String, service: ComponentName = component) {
        val extras = PersistableBundle().apply {
            putString("marker", marker)
            putString("opengbox.job.package", "guest-owned")
        }
        val job = JobInfo.Builder(id, service).setMinimumLatency(3600000).setExtras(extras).build()
        if (marker == "work") {
            for (value in listOf("one", "two")) {
                val intent = android.content.Intent("fixture.WORK").setPackage(pkg).putExtra("payload", value)
                assertEquals(JobScheduler.RESULT_SUCCESS, target.enqueue(job, android.app.job.JobWorkItem(intent)))
            }
        } else assertEquals(JobScheduler.RESULT_SUCCESS, target.schedule(job))
        val pending = requireNotNull(target.getPendingJob(id))
        assertEquals(marker, pending.extras.getString("marker"))
        assertEquals("guest-owned", pending.extras.getString("opengbox.job.package"))
        assertEquals(service, pending.service)
    }

    private fun output(app: InstalledApp) =
        File(engine.paths.dataDir(app.userId, pkg, app.instanceId), "files/fixture-job-$id.txt")

    private fun runJob(app: InstalledApp, marker: String, namespace: String? = null, extra: List<String> = emptyList()) {
        val hostName = namespace?.let { "opengbox.$pkg.$it" }
        val delegate = if (android.os.Build.VERSION.SDK_INT >= 34 && hostName != null) host.forNamespace(hostName) else host
        val job = delegate.allPendingJobs.single {
            it.extras.getString("opengbox.job.package") == pkg &&
                it.extras.getInt("opengbox.job.instance") == app.instanceId &&
                it.extras.getInt("opengbox.job.id") == id
        }
        val options = hostName?.let { "-n $it " }.orEmpty()
        val command = "cmd jobscheduler run -f -u 0 $options${context.packageName} ${job.id}"
        val result = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
        val output = output(app)
        val until = SystemClock.elapsedRealtime() + 20000
        while ((!output.exists() || delegate.getPendingJob(job.id) != null) && SystemClock.elapsedRealtime() < until) {
            SystemClock.sleep(100)
        }
        assertTrue("No callback for ${app.processKey}, $result", output.exists())
        assertEquals(listOf("$id", marker, "guest-owned", "marker,opengbox.job.package") + extra, output.readLines())
        assertNull("Host job was not acknowledged", delegate.getPendingJob(job.id))
    }

    private fun prepare(): InstalledApp {
        val source = engine.registry.find(pkg, 1)
        val installed = source != null && context.packageManager.getPackageArchiveInfo(
            source.apkPath, android.content.pm.PackageManager.GET_SERVICES,
        )?.services?.any { it.name == component.className } == true
        if (InstrumentationRegistry.getArguments().getString("requireGuest") == "true") assertTrue(installed)
        assumeTrue(installed)
        // Instrumentation force-stops the target before startup. Exercise a
        // normal launch and return it to the background before scheduling.
        val launcher = instrumentation.startActivitySync(
            android.content.Intent(context, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        instrumentation.runOnMainSync { launcher.moveTaskToBack(true) }
        instrumentation.waitForIdleSync()
        return requireNotNull(source)
    }

    @Test fun queuedWorkKeepsItsConnectionUntilEveryItemIsCompleted() = delayed("work")
    @Test fun asynchronousFinishRestoresTheGuestNamespace() = delayed("async")

    @Test fun jobStartsInTheDeclaredWorkerOfItsOwnInstallation() {
        withProbeCopy(engine, prepare()) { copy ->
            val target = scheduler(copy)
            val process = "$pkg:job"
            val worker = ComponentName(pkg, "$pkg.WorkerJobService")
            check(target.getPendingJob(id) == null && !output(copy).exists())
            try {
                schedule(target, "worker", worker)
                runJob(copy, "worker", extra = listOf("WorkerJobService",
                    if (android.os.Build.VERSION.SDK_INT >= 28) process else "legacy"))
                assertNotNull(engine.processSlots.indexOf(copy.processKeyFor(process)))
                assertNull(engine.processSlots.indexOf(copy.processKey))
            } finally {
                target.cancel(id)
                output(copy).delete()
            }
        }
    }

    @Test fun systemJobRunsWhileAnotherInstanceIsWaitingInBind() {
        val original = prepare()
        withBlockedProbeBind(context) { delayed("async", original) }
    }

    private fun delayed(marker: String, original: InstalledApp = prepare()) {
        val namespace = if (android.os.Build.VERSION.SDK_INT >= 34) "fixture.callback" else null
        val root = scheduler(original)
        val target = if (namespace != null && android.os.Build.VERSION.SDK_INT >= 34) root.forNamespace(namespace) else root
        check(target.getPendingJob(id) == null && !output(original).exists())
        try {
            schedule(target, marker)
            val extra = buildList {
                if (namespace != null) add("namespace=$namespace")
                if (marker == "work") addAll(listOf("fixture.WORK=one", "fixture.WORK=two"))
                add("done")
            }
            runJob(original, marker, namespace, extra)
        } finally {
            target.cancel(id)
            output(original).delete()
        }
    }

    @Test fun staleSchedulerCannotChangeANewInstallationsJob() {
        val original = prepare()
        lateinit var old: JobScheduler
        var instance = 0
        withProbeCopy(engine, original) { copy ->
            instance = copy.instanceId
            old = scheduler(copy)
            schedule(old, "retire")
        }
        withProbeCopy(engine, original) { fresh ->
            assertEquals(instance, fresh.instanceId)
            val active = scheduler(fresh)
            try {
                schedule(active, "keep")
                assertNull(old.getPendingJob(id))
                assertTrue(old.allPendingJobs.isEmpty())
                if (android.os.Build.VERSION.SDK_INT >= 34) {
                    assertEquals(JobScheduler.PENDING_JOB_REASON_INVALID_JOB_ID, old.getPendingJobReason(id))
                }
                old.cancel(id)
                old.cancelAll()
                if (android.os.Build.VERSION.SDK_INT >= 34) old.cancelInAllNamespaces()
                val request = JobInfo.Builder(id, component).setMinimumLatency(3600000).build()
                assertTrue(runCatching { old.schedule(request) }.exceptionOrNull() is IllegalArgumentException)
                assertEquals("keep", active.getPendingJob(id)!!.extras.getString("marker"))
            } finally { active.cancel(id) }
        }
    }

    @Test fun uninstallRetiresOnlyItsOwnScheduledWork() {
        val original = prepare()
        val first = scheduler(original)
        check(first.getPendingJob(id) == null)
        val created = mutableListOf<Pair<JobScheduler, Int>>()
        try {
            schedule(first, "retained")
            withProbeCopy(engine, original) { copy ->
                val second = scheduler(copy)
                val namespaces = if (android.os.Build.VERSION.SDK_INT >= 34) listOf(null, "offline") else listOf(null)
                for (name in namespaces) {
                    val target = if (name == null) second else second.forNamespace(name)
                    val actual = if (name == null) host else host.forNamespace("opengbox.u0:i${copy.instanceId}:$pkg.$name")
                    check(target.getPendingJob(id) == null)
                    schedule(target, "retired")
                    val job = actual.allPendingJobs.single {
                        it.extras.getString("opengbox.job.package") == pkg &&
                            it.extras.getInt("opengbox.job.instance") == copy.instanceId &&
                            it.extras.getInt("opengbox.job.id") == id
                    }
                    created += actual to job.id
                }
            }
            assertEquals("retained", first.getPendingJob(id)!!.extras.getString("marker"))
            for ((manager, systemId) in created) {
                assertNull("Retired job still pending", manager.getPendingJob(systemId))
            }
        } finally {
            first.cancel(id)
            for ((manager, systemId) in created) manager.cancel(systemId)
        }
    }

    @Test fun sameJobIdExecutesAndCompletesInEachInstance() {
        val original = prepare()
        val first = scheduler(original)
        check(first.getPendingJob(id) == null && !output(original).exists())
        withProbeCopy(engine, original) { copy ->
            val second = scheduler(copy)
            try {
                schedule(first, "first")
                schedule(second, "second")
                assertEquals("first", first.getPendingJob(id)!!.extras.getString("marker"))
                second.cancelAll()
                assertNull(second.getPendingJob(id))
                assertNotNull(first.getPendingJob(id))
                schedule(second, "second")
                runJob(copy, "second")
                assertFalse(output(original).exists())
                assertNotNull(first.getPendingJob(id))
                runJob(original, "first")
            } finally {
                first.cancel(id)
                second.cancel(id)
                output(original).delete()
            }
        }
    }
}
