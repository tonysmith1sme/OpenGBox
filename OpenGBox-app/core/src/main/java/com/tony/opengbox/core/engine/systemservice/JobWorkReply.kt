package com.tony.opengbox.core.engine.systemservice

import android.app.job.JobWorkItem
import android.os.Parcel

internal object JobWorkReply {
    fun isDrained(reply: Parcel): Boolean {
        val position = reply.dataPosition()
        return try {
            reply.setDataPosition(0)
            reply.readException()
            reply.readTypedObject(JobWorkItem.CREATOR) == null
        } finally { reply.setDataPosition(position) }
    }
}
