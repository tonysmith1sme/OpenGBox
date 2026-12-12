package com.tony.opengbox.core.account

import android.accounts.AccountManager
import android.content.*
import android.os.Build
import com.tony.opengbox.core.engine.reflect.HiddenApi

/** Private cross-process account signal; Android protects its system equivalent. */
internal object AccountChanges {
    private const val ACTION = "com.tony.opengbox.ACCOUNTS_CHANGED"
    fun send(context: Context) {
        context.sendBroadcast(Intent(ACTION).setPackage(context.packageName))
    }
    fun install(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val manager = AccountManager.get(ctx)
                val callback = HiddenApi.getInstanceObject(manager, "mAccountsChangedBroadcastReceiver") as? BroadcastReceiver
                callback?.onReceive(ctx, Intent(AccountManager.LOGIN_ACCOUNTS_CHANGED_ACTION))
            }
        }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, IntentFilter(ACTION), Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, IntentFilter(ACTION))
    }
}
