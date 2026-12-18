package com.tony.opengbox.probe

import android.app.job.JobParameters
import android.app.job.JobService
import java.io.File

/** The test reads the result from each instance's own private directory. */
class WorkerJobService : ProbeJobService()

open class ProbeJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val marker = params.extras.getString("marker") ?: return false
        if (marker == "worker") {
            val process = if (android.os.Build.VERSION.SDK_INT >= 28) android.app.Application.getProcessName() else "legacy"
            record(params, marker, listOf(javaClass.simpleName, process))
            return false
        }
        if (marker == "async" || marker == "work") {
            android.os.Handler(mainLooper).postDelayed({
                val details = mutableListOf<String>()
                if (android.os.Build.VERSION.SDK_INT >= 34) details += "namespace=" + params.jobNamespace
                try {
                    if (marker == "work") {
                        val first = requireNotNull(params.dequeueWork())
                        val second = requireNotNull(params.dequeueWork())
                        check(params.dequeueWork() == null)
                        for (item in listOf(first, second)) {
                            val intent = requireNotNull(item.intent)
                            details += "${intent.action}=${intent.getStringExtra("payload")}"
                            params.completeWork(item)
                        }
                        check(params.dequeueWork() == null)
                    } else {
                        jobFinished(params, false)
                    }
                    details += "done"
                } catch (failure: Exception) {
                    details += "failure=" + failure.javaClass.simpleName
                }
                record(params, marker, details)
            }, 600)
            return true
        }
        record(params, marker, emptyList())
        return false
    }

    private fun record(params: JobParameters, marker: String, details: List<String>) {
        val result = File(filesDir, "fixture-job-${params.jobId}.txt")
        val temporary = File(filesDir, "${result.name}.tmp")
        temporary.writeText((listOf(
            params.jobId.toString(), marker, params.extras.getString("opengbox.job.package"),
            params.extras.keySet().sorted().joinToString(","),
        ) + details).joinToString("\n"))
        check(temporary.renameTo(result))
    }
    override fun onStopJob(params: JobParameters) = false
}
