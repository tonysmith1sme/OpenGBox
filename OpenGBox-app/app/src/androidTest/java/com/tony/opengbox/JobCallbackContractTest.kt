package com.tony.opengbox

import com.tony.opengbox.core.engine.reflect.NativeFields
import org.junit.Assert.*
import org.junit.Test

class JobCallbackContractTest {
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
        assertTrue(field.type.name in setOf("android.app.job.IJobCallback", "android.os.IBinder"))
        android.util.Log.i("OpenGBoxJobContract", names.zip(codes).joinToString())
    }
}
