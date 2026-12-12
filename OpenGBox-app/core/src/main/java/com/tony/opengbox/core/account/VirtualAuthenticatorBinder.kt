package com.tony.opengbox.core.account

import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.os.*

/** Container-owned authenticator transport. The platform transport requires a
 * privileged system AccountManager, which a user-space container cannot be. */
internal class VirtualAuthenticatorBinder(private val authenticator: Any) : Binder() {
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
        Thread(task, "opengbox-authenticator").apply { isDaemon = true }
    }
    override fun getInterfaceDescriptor() = "android.accounts.IAccountAuthenticator"
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == INTERFACE_TRANSACTION) { reply?.writeString(interfaceDescriptor); return true }
        if (code != 3) return false
        data.enforceInterface(interfaceDescriptor)
        val callback = data.readStrongBinder() ?: return false
        val account = data.readTypedObject(Account.CREATOR) ?: return false
        val scope = data.readString() ?: return false
        val options = data.readTypedObject(Bundle.CREATOR) ?: Bundle()
        val authContext = authenticator.javaClass.getDeclaredField("context").apply { isAccessible = true }
            .get(authenticator) as android.content.Context
        val callerPackage = options.getString("androidPackageName")
        val uid = options.getInt("callerUid")
        com.tony.opengbox.core.engine.logger.Logger.i(
            "authenticator caller package=$callerPackage uid=$uid pid=${options.getInt("callerPid")} " +
                "packages=${authContext.packageManager.getPackagesForUid(uid)?.joinToString()}",
        )
        val parcel = Parcel.obtain()
        val response = try {
            parcel.writeStrongBinder(callback)
            parcel.setDataPosition(0)
            AccountAuthenticatorResponse.CREATOR.createFromParcel(parcel)
        } finally { parcel.recycle() }
        worker.execute {
            try {
                val method = authenticator.javaClass.getMethod(
                    "getAuthToken", AccountAuthenticatorResponse::class.java,
                    Account::class.java, String::class.java, Bundle::class.java,
                )
                val result = method.invoke(authenticator, response, account, scope, options) as? Bundle
                if (result != null) response.onResult(result)
            } catch (error: Exception) {
                val cause = (error as? java.lang.reflect.InvocationTargetException)?.targetException ?: error
                com.tony.opengbox.core.engine.logger.Logger.w("authenticator invocation failed=${cause.javaClass.simpleName}")
                response.onError(1, "Container authenticator request failed")
            }
        }
        return true
    }
}
