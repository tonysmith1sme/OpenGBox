package com.tony.opengbox.core.engine.reflect

import com.tony.opengbox.core.engine.jni.NativeIo
import java.lang.reflect.Field

/** Resolve hidden fields through an attached native thread, without ART offsets. */
object NativeFields {
    fun find(owner: Class<*>, name: String, signature: String, static: Boolean = false): Field {
        runCatching { return owner.getDeclaredField(name).apply { isAccessible = true } }
        check(NativeIo.ensureLoaded() == NativeIo.Status.LOADED) { "Native field access unavailable" }
        return requireNotNull(resolve(owner, name, signature, static)) { "Missing field ${owner.name}.$name" }
            .apply { isAccessible = true }
    }

    private external fun resolve(owner: Class<*>, name: String, signature: String, static: Boolean): Field?
}
