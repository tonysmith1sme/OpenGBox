package com.tony.opengbox.core.account

import android.content.Context
import android.content.Intent

/**
 * 容器里的 Google 账号中心（对应 GBox 的 `GoogleAccountManagerActivity`）。
 *
 * 反编译 GBox 1.8.4 得到的形态：
 * ```
 * com.gbox.android.activities.GoogleAccountManagerActivity     账号管理页（Activity，不是对话框）
 *   ├ res/layout/activity_google_accounts_manager.xml          列表 + 底部 “Add account”
 *   └ GoogleAccountsAdapter                                    每行：Google 图标 / 账号名 / 当前账号勾 / 退出图标
 * com.gbox.android.viewmodels.GoogleAccountsViewModel          AccountManager 查询 + addOnAccountsUpdatedListener
 * com.gbox.android.dialog.GoogleAccountAlertDialog             单账号确认框
 * 资源串：My Google Account / Add account / No G accounts found yet
 * ```
 * 也就是说 GBox 自己不存账号，**账号与 token 全在 microG 里**，它的设置页只是：
 * 列出 `com.google` 账号（可多个）→ “Add account”拉起 microG 登录 → 每行的退出图标删掉那一个。
 *
 * 我们的容器是同一套结构：
 * - 账号/token 的真实来源是 microG，它写入时被 [AccountServiceInjector] 抄进
 *   [ContainerAccounts]（`addAccountExplicitly` / `setPassword` / `setAuthToken`）；
 * - Play Store 读账号时由 [AccountServiceInjector] 用 [ContainerAccounts] 应答；
 * - 所以“退出登录” = 清掉容器这份镜像，并顺手把 microG 那边的账号也删掉（能做就做）。
 */
object GoogleAccountCenter {

    /** 一个账号的展示状态。 */
    data class State(
        val name: String,
        val type: String,
        /** 有没有 googleplay 作用域的 token。 */
        val hasPlayToken: Boolean,
        /** token 是否已过期（没有 token 也算过期）。 */
        val expired: Boolean,
        /** 当前正在被 Play Store 使用的那一个（GBox 行内的勾）。 */
        val current: Boolean = false,
    ) {
        val signedIn: Boolean get() = hasPlayToken && !expired

        /** 行内第二行文字。 */
        val status: String
            get() = when {
                signedIn && current -> "已登录 · 当前使用"
                signedIn -> "已登录"
                // Google 的登录页不接受“设备上已存在的账号”重复登录，
                // 所以提示语不能写成“点刷新登录”，只能是先退出再登。
                !hasPlayToken -> "未授权 Play，点此退出后重新登录"
                else -> "登录已过期，点此退出后重新登录"
            }
    }

    /** microG 的包名与登录页（与 GBox 用的同一个入口）。 */
    private const val MICROG_PACKAGE = "com.google.android.gms"
    private const val MICROG_LOGIN_ACTIVITY = "org.microg.gms.auth.login.LoginActivity"

    /** 容器里的全部 `com.google` 账号；列表顺序即存储顺序。 */
    fun states(store: ContainerAccounts): List<State> {
        val raw = store.list().map { acc ->
            val hasToken = runCatching { store.peekToken(acc, PLAY_SCOPE) != null }.getOrDefault(false)
            State(
                name = acc.name,
                type = acc.type,
                hasPlayToken = hasToken,
                expired = runCatching { store.isTokenExpired(acc, PLAY_SCOPE) }.getOrDefault(true),
            )
        }
        // GBox 的规则：命不中“当前账号”时，把列表第一个当成当前账号（见 GoogleAccountsViewModel.k）。
        val currentIndex = raw.indexOfFirst { it.signedIn }.takeIf { it >= 0 }
            ?: raw.indices.firstOrNull()
            ?: return raw
        return raw.mapIndexed { i, st -> if (i == currentIndex) st.copy(current = true) else st }
    }

    /** 一行摘要，给设置页副标题用。 */
    fun summary(store: ContainerAccounts): String {
        val list = states(store)
        if (list.isEmpty()) return "未登录（点此登录 Google 账号）"
        val signed = list.count { it.signedIn }
        return when {
            signed == list.size && list.size == 1 -> list.first().name
            signed == list.size -> "${list.size} 个账号：${list.joinToString("、") { it.name }}"
            else -> "${list.joinToString("、") { it.name }}（${list.size - signed} 个需要重新登录）"
        }
    }

    /**
     * 退出登录（对应 GBox 行内的退出图标）。
     *
     * 两步都做：
     * 1. 清掉容器镜像（Play Store 立刻看不到账号）；
     * 2. 尽力让 microG 也忘掉（它自己的数据库），否则下次“登录”会被它当成已登录、直接跳过。
     *
     * @param names 要删的账号名；null 表示全删
     * @return 实际删掉的数量
     */
    fun logout(context: Context, store: ContainerAccounts, names: Collection<String>? = null): Int {
        val targets = store.list().filter { names == null || it.name in names }
        targets.forEach { acc ->
            runCatching { store.setToken(acc, PLAY_SCOPE, null) }
            runCatching { store.remove(acc) }
        }
        // microG 侧：通过容器里的 AccountManager 删（我们自己的中继会拦到 removeAccountExplicitly）
        runCatching {
            val am = android.accounts.AccountManager.get(context)
            targets.forEach { acc -> runCatching { am.removeAccountExplicitly(acc) } }
        }
        return targets.size
    }

    /**
     * 打开 microG 登录页（对应 GBox 的 “Add account”）。
     *
     * 仍然走容器页 `ProxyActivity`：microG 的 LoginActivity 必须跑在**容器上下文**里，
     * 否则它拿到的 AccountManager 是宿主系统的，写进去的账号 Play Store 看不到。
     *
     * 登录页自带“换个账号登录”，所以同一个入口既能加新账号，也能给已有账号续期。
     */
    fun login(context: Context): Boolean = runCatching {
        val intent = Intent().apply {
            setClassName(
                context,
                "com.tony.opengbox.core.engine.proxy.ProxyActivity",
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(
                "opengbox.extra.package",
                MICROG_PACKAGE,
            )
            putExtra(
                "opengbox.extra.component",
                "$MICROG_PACKAGE/$MICROG_LOGIN_ACTIVITY",
            )
        }
        context.startActivity(intent)
        true
    }.getOrElse { false }

    private const val PLAY_SCOPE = "oauth2:https://www.googleapis.com/auth/googleplay"
}
