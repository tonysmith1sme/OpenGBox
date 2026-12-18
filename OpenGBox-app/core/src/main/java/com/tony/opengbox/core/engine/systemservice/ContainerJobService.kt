package com.tony.opengbox.core.engine.systemservice

import android.app.job.*
import android.content.*
import android.os.*
import com.tony.opengbox.core.engine.servicehook.CrossProcClient

/** Real OS job entry, forwarding lifecycle to the guest IJobService. */
class ContainerJobService : JobService() {
    private val connections = HashMap<Int, ServiceConnection>()
    private val binders = HashMap<Int, IBinder>()
    private val active = HashMap<Int, JobParameters>()
    private val work = HashMap<Int, WorkInProgress>()
    private val client by lazy { CrossProcClient.of(applicationContext) }
    private fun transaction(name: String, descriptor: String = "android.app.job.IJobCallback"): Int? =
        runCatching {
            com.tony.opengbox.core.engine.reflect.NativeFields.find(
                Class.forName("$descriptor\$Stub"),
                "TRANSACTION_$name", "I", true,
            ).getInt(null)
        }.getOrNull()
    private val startTransaction by lazy { transaction("startJob", "android.app.job.IJobService") }
    private val networkTransaction by lazy { transaction("onNetworkChanged", "android.app.job.IJobService") }
    private val stopTransaction by lazy { transaction("stopJob", "android.app.job.IJobService") }
    private val dequeueTransaction by lazy { transaction("dequeueWork") }
    private val completeTransaction by lazy { transaction("completeWork") }
    private val finishedTransaction by lazy { transaction("jobFinished") }
    private val startAcknowledgedTransaction by lazy { transaction("acknowledgeStartMessage") }
    private val stopAcknowledgedTransaction by lazy { transaction("acknowledgeStopMessage") }
    private fun cleanup(params: JobParameters) {
        if (active[params.jobId] !== params) return
        active.remove(params.jobId)
        work.remove(params.jobId)
        binders.remove(params.jobId)
        connections.remove(params.jobId)?.let { runCatching { client.unbind(it) } }
    }

    private fun fail(params: JobParameters) {
        if (active[params.jobId] !== params) return
        try { jobFinished(params, true) } finally { cleanup(params) }
    }

    override fun onStartJob(params: JobParameters): Boolean {
        val scope = JobRoutingExtras.scope(params.extras) ?: return false
        val pkg = scope.pkg
        val cls = params.extras.getString("opengbox.job.class") ?: return false
        if (!JobServiceRoute.matches(this, scope, params.extras, params.jobId)) {
            com.tony.opengbox.core.engine.logger.Logger.w("Job invalid registration ${params.jobId}")
            return false
        }
        val engine = com.tony.opengbox.core.ContainerEngine.get(this)
        val owner = engine.registry.find(pkg, scope.instance) ?: return false
        val declared = engine.services.declaredService(owner, cls) ?: return false
        active[params.jobId]?.let { previous ->
            try {
                binders[params.jobId]?.let { binder ->
                    runCatching { dispatch(binder, requireNotNull(stopTransaction), previous) }
                }
            } finally { cleanup(previous) }
        }
        active[params.jobId] = params
        work[params.jobId] = WorkInProgress()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (active[params.jobId] !== params) return
                if (service == null) { fail(params); return }
                binders[params.jobId] = service
                runCatching { dispatch(service, requireNotNull(startTransaction) { "Missing startJob contract" }, params) }
                    .onFailure {
                        com.tony.opengbox.core.engine.logger.Logger.w("Job dispatch ${params.jobId} failed (${it.javaClass.simpleName})")
                        fail(params)
                    }
            }
            override fun onServiceDisconnected(name: ComponentName?) { fail(params) }
            override fun onBindingDied(name: ComponentName?) { fail(params) }
            override fun onNullBinding(name: ComponentName?) {
                com.tony.opengbox.core.engine.logger.Logger.w("Job null binding ${params.jobId}")
                fail(params)
            }
        }
        connections[params.jobId] = conn
        val bound = runCatching {
            // Execute the validated guest job as its own owner. An ordinary
            // foreign request must still fail for a private service.
            client.bind(Intent().setComponent(ComponentName(pkg, cls)), conn, pkg, pkg,
                targetInstanceId = scope.instance, targetUserId = scope.user,
                processName = declared.processName?.takeUnless { it == pkg },
                installationId = JobRoutingExtras.installation(params.extras))
        }.onFailure {
            com.tony.opengbox.core.engine.logger.Logger.w("Job bind ${params.jobId} failed (${it.javaClass.simpleName})")
        }.getOrDefault(false)
        if (!bound) {
            cleanup(params)
            return false
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        val current = active[params.jobId]
        if (current != null) {
            try { runCatching { binders[params.jobId]?.let { dispatch(it, requireNotNull(stopTransaction) { "Missing stopJob contract" }, params, current) } } }
            finally { cleanup(current) }
        }
        return true
    }

    override fun onNetworkChanged(params: JobParameters) {
        val execution = active[params.jobId] ?: return
        val service = binders[params.jobId] ?: return
        val code = networkTransaction ?: return
        runCatching { dispatch(service, code, params, execution) }
            .onFailure {
                com.tony.opengbox.core.engine.logger.Logger.i("job network-change forwarding failed id=" + params.jobId)
            }
    }

    override fun onDestroy() {
        active.values.toList().forEach(::cleanup)
        super.onDestroy()
    }
    private fun dispatch(service: IBinder, code: Int, params: JobParameters, execution: JobParameters = params) {
        val queue = work[execution.jobId] ?: return
        val data = Parcel.obtain()
        try {
            val callbackField = runCatching {
                com.tony.opengbox.core.engine.reflect.NativeFields.find(
                    JobParameters::class.java, "callback", "Landroid/os/IBinder;",
                )
            }.getOrElse {
                com.tony.opengbox.core.engine.reflect.NativeFields.find(
                    JobParameters::class.java, "callback", "Landroid/app/job/IJobCallback;",
                )
            }
            val original = callbackField.get(params)
            val realCallback = when (original) {
                is IInterface -> original.asBinder()
                is IBinder -> original
                else -> error("Missing IJobCallback")
            }
            val callback = object : Binder() {
                override fun getInterfaceDescriptor() = "android.app.job.IJobCallback"
                override fun onTransact(transaction: Int, input: Parcel, output: Parcel?, flags: Int): Boolean {
                    if (transaction == INTERFACE_TRANSACTION) {
                        output?.writeString(interfaceDescriptor)
                        return true
                    }
                    input.enforceInterface(interfaceDescriptor)
                    input.readInt()
                    val remaining = input.dataPosition()
                    // The outer JobService has already acknowledged the bind
                    // asynchronously. Sending a second start ack can prematurely
                    // finish a still-running job in Android's JobServiceContext.
                    if (transaction == startAcknowledgedTransaction || transaction == stopAcknowledgedTransaction) {
                        val ongoing = input.readInt() != 0
                        if (transaction == startAcknowledgedTransaction && !ongoing) {
                            Handler(Looper.getMainLooper()).post {
                                if (active[execution.jobId] === execution) {
                                    try { jobFinished(execution, false) } finally { cleanup(execution) }
                                }
                            }
                        }
                        output?.writeNoException()
                        return true
                    }
                    val rewritten = Parcel.obtain()
                    return try {
                        rewritten.writeInterfaceToken(interfaceDescriptor)
                        rewritten.writeInt(params.jobId)
                        rewritten.appendFrom(input, remaining, input.dataSize() - remaining)
                        rewritten.setDataPosition(0)
                        val delivered = realCallback.transact(transaction, rewritten, output, flags)
                        val queueDrained = when {
                            !delivered || output == null -> false
                            transaction == dequeueTransaction -> queue.dequeued(JobWorkReply.isDrained(output))
                            transaction == completeTransaction -> {
                                if (JobWorkReply.completed(output)) queue.completed()
                                false
                            }
                            else -> false
                        }
                        if (delivered && (transaction == finishedTransaction || queueDrained)) {
                            // Binder callbacks may arrive on a pool thread. Tables
                            // and ServiceConnection ownership stay on main.
                            Handler(Looper.getMainLooper()).post { cleanup(execution) }
                        }
                        if (!delivered) Handler(Looper.getMainLooper()).post { fail(execution) }
                        delivered
                    } catch (failure: Exception) {
                        // Preserve the Binder failure for the caller, but release
                        // this execution on the service's owning thread.
                        Handler(Looper.getMainLooper()).post { fail(execution) }
                        throw failure
                    } finally { rewritten.recycle() }
                }
            }
            val copyParcel = Parcel.obtain()
            val forwarded = try {
                params.writeToParcel(copyParcel, 0); copyParcel.setDataPosition(0)
                JobParameters.CREATOR.createFromParcel(copyParcel)
            } finally { copyParcel.recycle() }
            // Framework versions store either IBinder or IJobCallback here.
            val callbackInterface = Class.forName("android.app.job.IJobCallback")
            val typedCallback = java.lang.reflect.Proxy.newProxyInstance(
                callbackInterface.classLoader, arrayOf(callbackInterface),
            ) { proxy, method, args ->
                when (method.name) {
                    "asBinder" -> callback
                    "toString" -> "VirtualJobCallback"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args?.firstOrNull()
                    else -> error("Callback is transported through Binder")
                }
            }
            callbackField.set(forwarded,
                if (IBinder::class.java.isAssignableFrom(callbackField.type)) callback else typedCallback)
            // Keep the host id in callback arguments; guest sees its original id.
            val idField = com.tony.opengbox.core.engine.reflect.NativeFields.find(JobParameters::class.java, "jobId", "I")
            idField.setInt(forwarded, params.extras.getInt("opengbox.job.id", params.jobId))
            if (Build.VERSION.SDK_INT >= 34 && params.jobNamespace != null) {
                com.tony.opengbox.core.engine.reflect.NativeFields.find(
                    JobParameters::class.java, "mJobNamespace", "Ljava/lang/String;",
                ).set(forwarded, JobRoutingExtras.scope(params.extras)?.namespace)
            }
            com.tony.opengbox.core.engine.reflect.NativeFields.find(
                JobParameters::class.java, "extras", "Landroid/os/PersistableBundle;",
            ).set(forwarded, JobRoutingExtras.guestCopy(params.extras))
            data.writeInterfaceToken("android.app.job.IJobService")
            data.writeTypedObject(forwarded, 0)
            check(service.transact(code, data, null, IBinder.FLAG_ONEWAY))
            com.tony.opengbox.core.engine.logger.Logger.i("job lifecycle code=$code id=${params.jobId}")
        } finally { data.recycle() }
    }
}
