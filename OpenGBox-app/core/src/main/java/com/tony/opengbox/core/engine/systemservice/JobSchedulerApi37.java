package com.tony.opengbox.core.engine.systemservice;

import android.app.job.JobScheduler;
import java.lang.reflect.InvocationTargetException;
import java.time.Duration;
import java.util.Map;

/** Keep the SDK 36 build option while forwarding this public API on SDK 37+. */
abstract class JobSchedulerApi37 extends JobScheduler {
    public abstract Map<Integer, Duration> getPendingJobReasonStats(int id);

    @SuppressWarnings("unchecked")
    protected static Map<Integer, Duration> queryStats(JobScheduler target, int id) {
        try {
            return (Map<Integer, Duration>) JobScheduler.class
                .getMethod("getPendingJobReasonStats", int.class).invoke(target, id);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException) throw (RuntimeException) e.getCause();
            throw new IllegalStateException(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
