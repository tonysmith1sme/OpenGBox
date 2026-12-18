package com.tony.opengbox.core.engine.client

/** An Application may start its own services during provider startup or onCreate.
 * Re-entrant callers can use the attached instance, but never see a half-built
 * context. A failed build leaves no cached instance and may be retried. */
internal class InstanceInitialization<T : Any> {
    private val instances = HashMap<String, T>()
    private val building = HashSet<String>()

    @Synchronized
    fun get(key: String, build: (publish: (T) -> Unit) -> T): T {
        instances[key]?.let { return it }
        check(building.add(key)) { "Guest initialization re-entered before attach: $key" }
        try {
            val value = build { attached ->
                check(key in building && key !in instances)
                instances[key] = attached
            }
            check(instances[key] === value)
            return value
        } catch (failure: Throwable) {
            instances.remove(key)
            throw failure
        } finally {
            building.remove(key)
        }
    }

    @Synchronized fun peek(key: String): T? = instances[key]
    @Synchronized fun evict(key: String) { instances.remove(key) }
}
