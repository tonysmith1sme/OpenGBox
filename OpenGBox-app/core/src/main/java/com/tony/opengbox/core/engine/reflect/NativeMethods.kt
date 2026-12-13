package com.tony.opengbox.core.engine.reflect

import com.tony.opengbox.core.engine.jni.NativeIo
import java.lang.reflect.Method

object NativeMethods {
    fun staticContextMethod(owner: Class<*>, name: String): Method {
        runCatching {
            return owner.getDeclaredMethod(name, android.content.Context::class.java)
                .apply { isAccessible = true }
        }
        check(NativeIo.ensureLoaded() == NativeIo.Status.LOADED)
        return requireNotNull(resolve(owner, name, "(Landroid/content/Context;)V")) {
            "Missing method ${owner.name}.$name(Context)"
        }.apply { isAccessible = true }
    }

    private external fun resolve(owner: Class<*>, name: String, signature: String): Method?
}
