package com.tony.opengbox

import com.tony.opengbox.core.engine.reflect.NativeFields
import org.junit.Assert.*
import org.junit.Test

class JobCallbackContractTest {
    @Test fun allNamespaceOperationsAreIsolatedByInstanceAndSupportTheDefaultKey() {
        if (android.os.Build.VERSION.SDK_INT < 34) return
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val delegate = context.getSystemService(android.app.job.JobScheduler::class.java)
        val ctor = Class.forName("com.tony.opengbox.core.engine.systemservice.GuestJobScheduler")
            .getDeclaredConstructor(android.content.Context::class.java, String::class.java,
                android.app.job.JobScheduler::class.java, String::class.java, Integer.TYPE, Integer.TYPE)
        val pkg = "fixture.scope"
        fun scheduler(id: Int) = ctor.newInstance(context, pkg, delegate, null, 0, id) as android.app.job.JobScheduler
        val first = scheduler(1)
        val second = scheduler(2)
        val name = "work/fetch"
        val jobs = listOf(first, first.forNamespace(name), first.forNamespace("other"),
            second, second.forNamespace(name))
        try {
            for ((marker, scheduler) in jobs.withIndex()) {
                val job = android.app.job.JobInfo.Builder(72, android.content.ComponentName(pkg, "$pkg.Worker"))
                    .setMinimumLatency(3600000)
                    .setExtras(android.os.PersistableBundle().apply { putInt("marker", marker) }).build()
                assertEquals(1, scheduler.schedule(job))
                assertNotEquals(android.app.job.JobScheduler.PENDING_JOB_REASON_INVALID_JOB_ID, scheduler.getPendingJobReason(72))
                assertEquals(android.app.job.JobScheduler.PENDING_JOB_REASON_INVALID_JOB_ID, scheduler.getPendingJobReason(985317))
            }
            val list = first.forNamespace("other").pendingJobsInAllNamespaces
            assertEquals(setOf(null, name, "other"), list.keys)
            assertEquals(setOf(0, 1, 2), list.values.flatten().map { it.extras.getInt("marker") }.toSet())
            assertTrue(list.values.flatten().all { it.id == 72 && it.service.packageName == pkg })
            assertEquals(delegate.canRunUserInitiatedJobs(), first.canRunUserInitiatedJobs())
            first.forNamespace(name).cancelInAllNamespaces()
            assertTrue(first.pendingJobsInAllNamespaces.isEmpty())
            assertEquals(setOf(null, name), second.pendingJobsInAllNamespaces.keys)
            assertEquals(4, second.forNamespace(name).getPendingJob(72)?.extras?.getInt("marker"))
        } finally {
            jobs.forEach { it.cancel(72) }
        }
    }

    @Test fun dequeueReplyInspectionPreservesPayloadAndPosition() {
        val type = Class.forName("com.tony.opengbox.core.engine.systemservice.JobWorkReply")
        val instance = type.getField("INSTANCE").get(null)
        val inspect = type.getDeclaredMethod("isDrained", android.os.Parcel::class.java)
        for (empty in listOf(true, false)) {
            val reply = android.os.Parcel.obtain()
            try {
                reply.writeNoException()
                val item = if (empty) null else android.app.job.JobWorkItem(
                    android.content.Intent("fixture.WORK").putExtra("payload", "preserved"))
                reply.writeTypedObject(item, 0)
                val position = reply.dataPosition()
                assertEquals(empty, inspect.invoke(instance, reply))
                assertEquals(position, reply.dataPosition())
                reply.setDataPosition(0)
                reply.readException()
                val restored = reply.readTypedObject(android.app.job.JobWorkItem.CREATOR)
                if (empty) assertNull(restored) else {
                    assertEquals("fixture.WORK", restored!!.intent.action)
                    assertEquals("preserved", restored.intent.getStringExtra("payload"))
                }
            } finally { reply.recycle() }
        }
        val failure = android.os.Parcel.obtain()
        try {
            failure.writeException(SecurityException("fixture denied"))
            val position = failure.dataPosition()
            try { inspect.invoke(instance, failure); fail("Exception reply must propagate") }
            catch (expected: java.lang.reflect.InvocationTargetException) {
                assertTrue(expected.cause is SecurityException)
            }
            assertEquals(position, failure.dataPosition())
        } finally { failure.recycle() }
    }

    @Test fun jobIdStoreSerializesIndependentConnectionsAndSurvivesReopen() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val type = Class.forName("com.tony.opengbox.core.engine.systemservice.JobIdStore")
        val ctor = type.getDeclaredConstructor(android.content.Context::class.java)
        val allocate = type.getDeclaredMethod("allocate", String::class.java)
        val find = type.getDeclaredMethod("find", String::class.java)
        val prefix = "fixture.concurrent/" + java.util.UUID.randomUUID() + "/"
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = (0 until 16).map { index -> pool.submit<Int> {
                val store = ctor.newInstance(context) as android.database.sqlite.SQLiteOpenHelper
                try { allocate.invoke(store, prefix + index) as Int } finally { store.close() }
            } }
            val ids = futures.map { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }
            assertEquals(ids.size, ids.toSet().size)
            val store = ctor.newInstance(context) as android.database.sqlite.SQLiteOpenHelper
            try {
                ids.forEachIndexed { index, id ->
                    assertEquals(id, find.invoke(store, prefix + index))
                    assertEquals(id, allocate.invoke(store, prefix + index))
                }
                val shared = (0 until 8).map { pool.submit<Int> {
                    val other = ctor.newInstance(context) as android.database.sqlite.SQLiteOpenHelper
                    try { allocate.invoke(other, prefix + "shared") as Int } finally { other.close() }
                } }.map { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }
                assertEquals(1, shared.toSet().size)
            } finally { store.close() }
        } finally { pool.shutdownNow() }
    }

    @Test fun namespacesKeepSameGuestJobIdsIndependent() {
        if (android.os.Build.VERSION.SDK_INT < 34) return
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val delegate = context.getSystemService(android.app.job.JobScheduler::class.java)
        val ctor = Class.forName("com.tony.opengbox.core.engine.systemservice.GuestJobScheduler")
            .getDeclaredConstructor(android.content.Context::class.java, String::class.java,
                android.app.job.JobScheduler::class.java, String::class.java)
        ctor.isAccessible = true
        val root = ctor.newInstance(context, "fixture.namespaces", delegate, null) as android.app.job.JobScheduler
        val first = root.forNamespace("first")
        val second = root.forNamespace("second")
        fun job(marker: String) = android.app.job.JobInfo.Builder(77,
            android.content.ComponentName("fixture.namespaces", "fixture.namespaces.Worker"))
            .setMinimumLatency(3600000)
            .setExtras(android.os.PersistableBundle().apply { putString("marker", marker) }).build()
        try {
            assertEquals(1, first.schedule(job("first")))
            assertEquals(1, second.schedule(job("second")))
            assertEquals("first", first.getPendingJob(77)!!.extras.getString("marker"))
            assertEquals("second", second.getPendingJob(77)!!.extras.getString("marker"))
            assertTrue(root.allPendingJobs.none { it.id == 77 })
            first.cancelAll()
            assertNull(first.getPendingJob(77))
            assertNotNull(second.getPendingJob(77))
        } finally { first.cancelAll(); second.cancelAll() }
    }
    @Test fun pendingJobQueriesRestoreGuestIdentity() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val delegate = context.getSystemService(android.app.job.JobScheduler::class.java)
        val type = Class.forName("com.tony.opengbox.core.engine.systemservice.GuestJobScheduler")
        val ctor = type.getDeclaredConstructor(android.content.Context::class.java, String::class.java,
            android.app.job.JobScheduler::class.java, String::class.java)
        ctor.isAccessible = true
        val scheduler = ctor.newInstance(context, "fixture.jobs", delegate, null) as android.app.job.JobScheduler
        val prefs = context.getSharedPreferences("container_jobs", android.content.Context.MODE_PRIVATE)
        val foreignJob = android.app.job.JobInfo.Builder(991,
            android.content.ComponentName("fixture.other", "fixture.other.Worker"))
            .setMinimumLatency(3600000).build()
        try { scheduler.schedule(foreignJob); fail("Foreign component must not be rewritten as local") }
        catch (expected: SecurityException) {}
        val before = prefs.all
        assertNull(scheduler.getPendingJob(2147000001))
        scheduler.cancel(2147000001)
        assertEquals(before, prefs.all)
        val extras = android.os.PersistableBundle().apply { putString("payload", "preserved") }
        val component = android.content.ComponentName("fixture.jobs", "fixture.jobs.Worker")
        val job = android.app.job.JobInfo.Builder(31415, component).setExtras(extras)
            .setMinimumLatency(3600000)
            .setRequiredNetworkType(android.app.job.JobInfo.NETWORK_TYPE_ANY).setEstimatedNetworkBytes(123456, 7890)
            .setTransientExtras(android.os.Bundle().apply { putString("transient", "kept") }).build()
        try {
            assertEquals(android.app.job.JobScheduler.RESULT_SUCCESS, scheduler.schedule(job))
            val restored = requireNotNull(scheduler.getPendingJob(31415))
            assertEquals(31415, restored.id)
            assertEquals(component, restored.service)
            assertEquals(123456L, restored.estimatedNetworkDownloadBytes)
            assertEquals(7890L, restored.estimatedNetworkUploadBytes)
            assertEquals("kept", restored.transientExtras.getString("transient"))
            assertEquals(component, job.service)
            assertEquals(31415, job.id)
            assertEquals("preserved", restored.extras.getString("payload"))
            assertFalse(restored.extras.containsKey("opengbox.job.package"))
            assertTrue(scheduler.allPendingJobs.any { it.id == 31415 && it.service == component })
        } finally { scheduler.cancel(31415) }
    }

    @Test fun callbackTransactionsAndParameterTypesAreAvailable() {
        val stub = Class.forName("android.app.job.IJobCallback\$Stub")
        val names = listOf("jobFinished", "acknowledgeStartMessage", "acknowledgeStopMessage",
            "dequeueWork", "completeWork")
        val codes = names.map { name ->
            NativeFields.find(stub, "TRANSACTION_$name", "I", true).getInt(null)
        }
        assertEquals(codes.size, codes.toSet().size)
        assertTrue(codes.all { it > 0 })
        val serviceStub = Class.forName("android.app.job.IJobService\$Stub")
        val lifecycle = listOf("startJob", "stopJob").map {
            NativeFields.find(serviceStub, "TRANSACTION_$it", "I", true).getInt(null)
        }
        assertTrue(lifecycle.all { it > 0 })
        assertEquals(2, lifecycle.toSet().size)
        val field = NativeFields.find(android.app.job.JobParameters::class.java,
            "callback", "Landroid/app/job/IJobCallback;")
        assertEquals(android.os.PersistableBundle::class.java, NativeFields.find(
            android.app.job.JobParameters::class.java, "extras", "Landroid/os/PersistableBundle;").type)
        assertTrue(field.type.name in setOf("android.app.job.IJobCallback", "android.os.IBinder"))
        android.util.Log.i("OpenGBoxJobContract", names.zip(codes).joinToString())
    }
}
