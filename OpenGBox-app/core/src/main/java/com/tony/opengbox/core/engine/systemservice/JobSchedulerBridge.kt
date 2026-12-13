package com.tony.opengbox.core.engine.systemservice

/** Status exposed by the real component-routing scheduler installation. */
class JobSchedulerBridge {
    data class Result(val installed: Boolean, val note: String, val methods: Int = 0)
}
