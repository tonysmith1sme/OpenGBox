package com.tony.opengbox.core.account

import android.Manifest
import android.accounts.Account
import android.accounts.AccountManager
import android.accounts.AccountManagerCallback
import android.accounts.AccountManagerFuture
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * 账号桥（M4）。
 *
 * 现状：读取宿主上的 `com.google` 账号并代取 token。
 * 说明：真正的"容器内应用看到账号"需要 AMS/AccountManager 的 Binder Hook（M5 之后），
 * 这里先把数据面打通：账号列表、token 获取、错误分类，供后续 Hook 层调用。
 */
class AccountBridge(private val context: Context) {

    data class GoogleAccount(val name: String, val type: String)

    private val manager: AccountManager?
        get() = runCatching { AccountManager.get(context) }.getOrNull()

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.GET_ACCOUNTS) ==
            PackageManager.PERMISSION_GRANTED

    fun accounts(): List<GoogleAccount> {
        if (!hasPermission()) return emptyList()
        return runCatching {
            manager?.getAccountsByType(GOOGLE_ACCOUNT_TYPE)
                ?.map { GoogleAccount(it.name, it.type) }
                .orEmpty()
        }.getOrDefault(emptyList())
    }

    fun count(): Int = accounts().size

    /** 取 token（阻塞式回调包装成 suspend）。tokenType 例：`oauth2:https://www.googleapis.com/auth/googleplay`。 */
    suspend fun token(accountName: String, tokenType: String): Result<String> =
        suspendCancellableCoroutine { cont ->
            val am = manager
            if (am == null || !hasPermission()) {
                cont.resume(Result.failure(IllegalStateException("未授予 GET_ACCOUNTS 权限")))
                return@suspendCancellableCoroutine
            }

            val account = Account(accountName, GOOGLE_ACCOUNT_TYPE)
            am.getAuthToken(
                account,
                tokenType,
                null,
                true,
                object : AccountManagerCallback<Bundle> {
                    override fun run(future: AccountManagerFuture<Bundle>) {
                        val result = runCatching {
                            val bundle = future.result
                            bundle.getString(AccountManager.KEY_AUTHTOKEN)
                                ?: error(bundle.getString(AccountManager.KEY_ERROR_MESSAGE) ?: "未返回 token")
                        }
                        if (cont.isActive) cont.resume(result)
                    }
                },
                null,
            )
        }

    fun invalidate(accountName: String, tokenType: String, token: String) {
        runCatching { manager?.invalidateAuthToken(GOOGLE_ACCOUNT_TYPE, token) }
    }

    companion object {
        const val GOOGLE_ACCOUNT_TYPE = "com.google"
        const val PLAY_TOKEN_TYPE = "oauth2:https://www.googleapis.com/auth/googleplay"
    }
}
