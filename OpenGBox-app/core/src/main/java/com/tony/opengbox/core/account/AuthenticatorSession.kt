package com.tony.opengbox.core.account

import android.accounts.Account
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import com.tony.opengbox.core.engine.servicehook.CrossProcClient

/** Routes cache misses to microG's actual authenticator, rather than asking for a new login. */
internal class AuthenticatorSession(private val context: Context) {
    private val client = CrossProcClient(context)
    private val main = Handler(Looper.getMainLooper())

    fun token(account: Account, scope: String, options: Bundle, result: (Bundle) -> Unit) {
        var finished = false
        lateinit var connection: ServiceConnection
        lateinit var timeout: Runnable
        fun complete(bundle: Bundle) {
            main.post {
                if (!finished) {
                    finished = true
                    main.removeCallbacks(timeout)
                    client.unbind(connection)
                    com.tony.opengbox.core.engine.logger.Logger.i(
                        "authenticator result scope=$scope error=${bundle.getInt("errorCode", 0)} " +
                            "token=${!bundle.getString("authtoken").isNullOrEmpty()} intent=${bundle.containsKey("intent")}",
                    )
                    result(bundle)
                }
            }
        }
        fun error(code: Int) = Bundle().apply { putInt("errorCode", code) }
        val response = object : Binder() {
            override fun getInterfaceDescriptor(): String = "android.accounts.IAccountAuthenticatorResponse"
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code == INTERFACE_TRANSACTION) { reply?.writeString("android.accounts.IAccountAuthenticatorResponse"); return true }
                data.enforceInterface("android.accounts.IAccountAuthenticatorResponse")
                when (code) {
                    1 -> complete(data.readTypedObject(Bundle.CREATOR) ?: Bundle())
                    2 -> Unit // onRequestContinued
                    3 -> { val errorCode = data.readInt(); data.readString(); complete(error(errorCode)) }
                    else -> return false
                }
                return true
            }
        }
        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service == null) { complete(error(1)); return }
                val data = Parcel.obtain()
                try {
                    data.writeInterfaceToken("android.accounts.IAccountAuthenticator")
                    data.writeStrongBinder(response)
                    data.writeTypedObject(account, 0)
                    data.writeString(scope)
                    data.writeTypedObject(options, 0)
                    if (!service.transact(3, data, null, IBinder.FLAG_ONEWAY)) complete(error(1))
                } catch (_: Exception) { complete(error(1)) } finally { data.recycle() }
            }
            override fun onServiceDisconnected(name: ComponentName?) { complete(error(1)) }
        }
        timeout = Runnable { complete(error(3)) }
        main.postDelayed(timeout, 60_000)
        val intent = Intent("android.accounts.AccountAuthenticator").setComponent(
            ComponentName("com.google.android.gms", "org.microg.gms.auth.loginservice.GoogleLoginService"),
        )
        client.bind(intent, connection, context.packageName, "com.google.android.gms")
    }
}
