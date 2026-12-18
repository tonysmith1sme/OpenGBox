package com.tony.opengbox.core.engine.servicehook

import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Keep bind, unbind and start in order for one destination. A slow service
 * must not hold up unrelated apps or other instances on the same client. */
internal class ServiceDispatchQueue(private val workers: Executor = pool) {
    data class Target(val user: Int, val pkg: String, val instance: Int, val process: String?)
    private val pending = mutableMapOf<Target, ArrayDeque<() -> Unit>>()

    fun hasPending(target: Target): Boolean = synchronized(pending) { target in pending }

    fun execute(target: Target, task: () -> Unit) {
        val first = synchronized(pending) {
            val queue = pending.getOrPut(target) { ArrayDeque() }
            queue.addLast(task)
            queue.size == 1
        }
        if (first) dispatch(target, task)
    }

    private fun dispatch(target: Target, task: () -> Unit) {
        workers.execute {
            try {
                task()
            } finally {
                val next = synchronized(pending) {
                    val queue = pending.getValue(target)
                    queue.removeFirst()
                    if (queue.isEmpty()) pending.remove(target)
                    queue.firstOrNull()
                }
                if (next != null) dispatch(target, next)
            }
        }
    }

    companion object {
        // Reclaim idle workers even if a guest process remains cached by Android.
        private val pool by lazy {
            ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
                Thread(task, "opengbox-crossproc").apply { isDaemon = true }
            }.apply { allowCoreThreadTimeOut(true) }
        }
    }
}
