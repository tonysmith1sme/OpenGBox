package com.tony.opengbox.core.engine.systemservice

import android.app.job.JobWorkItem
import android.os.Parcel

internal object JobWorkReply {
    fun completed(reply: Parcel): Boolean {
        val position = reply.dataPosition()
        return try {
            reply.setDataPosition(0)
            reply.readException()
            reply.readInt() != 0
        } finally { reply.setDataPosition(position) }
    }

    fun isDrained(reply: Parcel): Boolean {
        val position = reply.dataPosition()
        return try {
            reply.setDataPosition(0)
            reply.readException()
            reply.readTypedObject(JobWorkItem.CREATOR) == null
        } finally { reply.setDataPosition(position) }
    }
}

/** Empty dequeue is terminal only when all previously delivered items have
 * been acknowledged. Android validates the work ID on completeWork. */
internal class WorkInProgress {
    private var count = 0

    @Synchronized fun dequeued(empty: Boolean): Boolean {
        if (!empty) count++
        return empty && count == 0
    }

    @Synchronized fun completed() {
        if (count > 0) count--
    }
}
