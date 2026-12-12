package com.tony.opengbox.core.engine.systemservice

import android.app.job.*
import android.content.*
import android.os.*
import com.tony.opengbox.core.engine.reflect.HiddenApi
import com.tony.opengbox.core.engine.servicehook.CrossProcClient

/** Real OS job entry, forwarding lifecycle to the guest IJobService. */
class ContainerJobService : JobService() {
    private val connections = HashMap<Int, ServiceConnection>()
    private val binders = HashMap<Int, IBinder>()
    private val client by lazy { CrossProcClient(this) }
    override fun onStartJob(params: JobParameters): Boolean {
        val pkg = params.extras.getString("opengbox.job.package") ?: return false
        val cls = params.extras.getString("opengbox.job.class") ?: return false
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service == null) { jobFinished(params, true); return }
                binders[params.jobId] = service
                dispatch(service, 1, params)
            }
            override fun onServiceDisconnected(name: ComponentName?) { jobFinished(params, true) }
        }
        connections[params.jobId] = conn
        client.bind(Intent().setComponent(ComponentName(pkg, cls)), conn, packageName, pkg)
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean {
        binders.remove(params.jobId)?.let { dispatch(it, 2, params) }
        connections.remove(params.jobId)?.let { client.unbind(it) }
        return true
    }
    private fun dispatch(service: IBinder, code: Int, params: JobParameters) {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken("android.app.job.IJobService")
            data.writeTypedObject(params, 0)
            check(service.transact(code, data, null, IBinder.FLAG_ONEWAY))
            com.tony.opengbox.core.engine.logger.Logger.i("job lifecycle code=$code id=${params.jobId}")
        } finally { data.recycle() }
    }
}
