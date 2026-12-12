package com.tony.opengbox.core.account

import android.accounts.Account
import android.content.Context
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * 容器自己的账号存储。
 *
 * 为什么需要：宿主的 `AccountManagerService` 里没有 `com.google` 的 authenticator
 * （宿主系统没装 microG/GMS），所以 guest 调
 *
 * ```
 * AccountManager.addAccountExplicitly(account, password, userdata)
 * AccountManager.setAuthToken(account, type, token)
 * ```
 *
 * 一律会被系统拒绝（`SecurityException: caller is not the authenticator`）。
 * 登录流程因此永远"成功不了"—— 页面走完了，账号却没落地。
 *
 * 这里把账号数据放在容器自己的存储里，由 [AccountServiceInjector] 在 Binder 层
 * 接管 `IAccountManager` 的读写方法，使 guest 视角下账号真的存在。
 *
 * 持久化为 `files/container/accounts.json`，多进程共享（同 uid 数据目录）。
 */
class ContainerAccounts(context: Context) {
    private val changeContext = context

    /** 一个账号的完整数据。 */
    data class Entry(
        var password: String? = null,
        val tokens: MutableMap<String, String> = mutableMapOf(),
        val userData: MutableMap<String, String> = mutableMapOf(),
    )

    private val file = File(File(context.filesDir, "container").apply { mkdirs() }, "accounts.json")

    /** key = "name\u0000type" */
    private val entries = LinkedHashMap<String, Entry>()

    private companion object {
        // File locks overlap within a JVM; serialize all instances here first.
        val processLock = Any()
    }

    private val lock = processLock

    /** Reload under an interprocess lock before every read or mutation. */
    private inline fun <T> access(block: () -> T): T = synchronized(lock) {
        RandomAccessFile(File(file.parentFile, "accounts.lock"), "rw").use { guard ->
            guard.channel.lock().use {
                load()
                block()
            }
        }
    }

    init {
        access { }
    }

    private fun key(name: String, type: String): String = "$name\u0000$type"

    private fun load() {
        synchronized(lock) {
            entries.clear()
            if (!file.isFile) return
            run {
                val root = JSONObject(file.readText())
                val arr = root.optJSONArray("accounts") ?: return
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val name = o.optString("name")
                    val type = o.optString("type")
                    if (name.isEmpty() || type.isEmpty()) continue
                    val entry = Entry(password = o.optString("password").takeIf { it.isNotEmpty() })
                    o.optJSONObject("tokens")?.let { t ->
                        t.keys().forEach { k -> entry.tokens[k] = t.optString(k) }
                    }
                    o.optJSONObject("userData")?.let { u ->
                        u.keys().forEach { k -> entry.userData[k] = u.optString(k) }
                    }
                    entries[key(name, type)] = entry
                }
            }
        }
    }

    private fun save() {
        synchronized(lock) {
            run {
                val arr = JSONArray()
                entries.forEach { (k, e) ->
                    val parts = k.split('\u0000')
                    val o = JSONObject()
                    o.put("name", parts.getOrElse(0) { "" })
                    o.put("type", parts.getOrElse(1) { "" })
                    e.password?.let { o.put("password", it) }
                    o.put("tokens", JSONObject(e.tokens as Map<*, *>))
                    o.put("userData", JSONObject(e.userData as Map<*, *>))
                    arr.put(o)
                }
                val root = JSONObject().put("accounts", arr)
                val tmp = File(file.parentFile, "accounts.json.tmp")
                tmp.writeText(root.toString())
                if (!tmp.renameTo(file)) {
                    file.writeText(root.toString())
                    tmp.delete()
                }
            }
        }
    }

    fun list(): List<Account> = access {
        entries.keys.mapNotNull { k ->
            val parts = k.split('\u0000')
            if (parts.size != 2) null else Account(parts[0], parts[1])
        }
    }

    fun size(): Int = access { entries.size }

    fun add(account: Account, password: String?, extras: Bundle?): Boolean = access {
        val k = key(account.name, account.type)
        if (entries.containsKey(k)) return false
        val entry = Entry(password = password)
        extras?.keySet()?.forEach { name ->
            extras.getString(name)?.let { entry.userData[name] = it }
        }
        entries[k] = entry
        save()
        AccountChanges.send(changeContext)
        true
    }

    fun remove(account: Account): Boolean = access {
        val removed = entries.remove(key(account.name, account.type)) != null
        if (removed) {
            save()
            AccountChanges.send(changeContext)
        }
        removed
    }

    fun setPassword(account: Account, password: String?) = access {
        entries[key(account.name, account.type)]?.let {
            it.password = password
            save()
        }
    }

    fun password(account: Account): String? = access {
        entries[key(account.name, account.type)]?.password
    }

    fun setToken(account: Account, tokenType: String, token: String?) = access {
        val entry = entries[key(account.name, account.type)] ?: return
        if (token.isNullOrEmpty()) entry.tokens.remove(tokenType) else entry.tokens[tokenType] = token
        save()
    }

    fun peekToken(account: Account, tokenType: String): String? = access {
        entries[key(account.name, account.type)]?.tokens?.get(tokenType)
    }

    /**
     * 这个 token 是不是已经过期了。
     *
     * microG 把过期时间写在 `userData` 里，键长这样：
     * ```
     * EXP.com.android.vending:38918a45...:oauth2:https://www.googleapis.com/auth/googleplay
     * ```
     * 值是 epoch 秒。之前我们完全没看它 —— 容器闲置几天后 token 过期，
     * 我们照样把死 token 交给 Play Store，于是首页变成
     * 「出了点问题 / 需要进行身份验证」，而不是像真机那样**静默刷新**。
     *
     * @param tokenType 调用方点名的作用域；空串表示"随便哪个"，此时看 googleplay 那条
     */
    fun isTokenExpired(account: Account, tokenType: String): Boolean = access {
        val entry = entries[key(account.name, account.type)] ?: return true
        val scope = tokenType.ifBlank { "https://www.googleapis.com/auth/googleplay" }
        val now = System.currentTimeMillis() / 1000
        // PLAY/EXP 键可能带调用方前缀，取所有后缀匹配的过期时间里最大的那个
        val exps = entry.userData.entries
            .filter { it.key.startsWith("EXP.") && it.key.endsWith(scope) }
            .mapNotNull { it.value.toLongOrNull() }
        if (exps.isEmpty()) return false   // 没有过期信息：按可用处理（真机也可能没有）
        return exps.max() <= now + 60      // 留 1 分钟余量
    }

    /**
     * 该账号唯一的 token（`tokenType` 为空时用）。
     *
     * 容器里 Play Store 有些调用不带 tokenType（实测 `startAddAccountSession` 就是空串），
     * 这时候把账号现有的 token 交出去比"回一个需要登录的 Intent"更接近真实行为。
     *
     * @return tokenType to token，没有或有多个时返回 null（多个时不猜）
     */
    fun singleToken(account: Account): Pair<String, String>? = access {
        val entry = entries[key(account.name, account.type)] ?: return null
        if (entry.tokens.size != 1) return null
        entry.tokens.entries.firstOrNull()?.let { it.key to it.value }
    }

    /**
     * 作废某个 token（`AccountManager.invalidateAuthToken` 的容器内应答）。
     *
     * @return 是否真的删掉了东西
     */
    fun invalidateToken(type: String, token: String): Boolean = access {
        var changed = false
        entries.entries.forEach { (key, entry) ->
            if (!key.endsWith("\u0000$type")) return@forEach
            entry.tokens.entries.filter { it.value == token }.map { it.key }
                .forEach { entry.tokens.remove(it); changed = true }
        }
        if (changed) save()
        changed
    }

    fun setUserData(account: Account, key: String, value: String?) = access {
        val entry = entries[key(account.name, account.type)] ?: return
        if (value.isNullOrEmpty()) entry.userData.remove(key) else entry.userData[key] = value
        save()
    }

    fun userData(account: Account, key: String): String? = access {
        entries[key(account.name, account.type)]?.userData?.get(key)
    }

    fun exists(account: Account): Boolean = access {
        entries.containsKey(key(account.name, account.type))
    }
}
