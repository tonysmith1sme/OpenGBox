package com.tony.opengbox.probe

import android.app.job.JobParameters
import android.app.job.JobService
import java.io.File

/** The test reads the result from each instance's own private directory. */
class ProbeJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val marker = params.extras.getString("marker") ?: return false
        val result = File(filesDir, "fixture-job-${params.jobId}.txt")
        val temporary = File(filesDir, "${result.name}.tmp")
        temporary.writeText(listOf(
            params.jobId.toString(), marker, params.extras.getString("opengbox.job.package"),
            params.extras.keySet().sorted().joinToString(","),
        ).joinToString("\n"))
        check(temporary.renameTo(result))
        return false
    }
    override fun onStopJob(params: JobParameters) = false
}
