package com.tony.opengbox.core

import com.tony.opengbox.core.account.AccountQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 账号服务注入的纯逻辑单测。
 *
 * 重点不是"能不能注入"（那要在真机上看），而是**参数下标不能错**：
 * 下标错了就会把某个包名当成账号类型，于是返回 0 个账号——表现为"注入成功但看不到账号"，
 * 这种 bug 在真机上极难定位，所以在纯逻辑层先钉死。
 */
class AccountQueryTest {

    private val descriptor = "android.accounts.IAccountManager"

    @Test
    fun `getAccountsAsUser 的类型在第一个位置`() {
        val strings = listOf(descriptor, "com.google", "com.tony.opengbox", "android")
        assertEquals("com.google", AccountQuery.pickType(strings, "getAccountsAsUser"))
    }

    @Test
    fun `getAccountsForPackage 的类型在第三个位置`() {
        val strings = listOf(descriptor, "com.example.app", "10123", "com.google")
        assertEquals("com.google", AccountQuery.pickType(strings, "getAccountsForPackage"))
    }

    @Test
    fun `getAccountsByTypeForPackage 的类型在第一个位置`() {
        val strings = listOf(descriptor, "com.google", "com.example.app", "android")
        assertEquals("com.google", AccountQuery.pickType(strings, "getAccountsByTypeForPackage"))
    }

    @Test
    fun `未知方法不加过滤`() {
        assertNull(AccountQuery.pickType(listOf(descriptor, "com.google"), "addAccount"))
        assertNull(AccountQuery.typeArgIndex("getAccountsAndVisibilityForPackage"))
    }

    @Test
    fun `字符串不足时返回空而不是越界`() {
        assertNull(AccountQuery.pickType(listOf(descriptor), "getAccountsForPackage"))
        assertNull(AccountQuery.pickType(emptyList(), "getAccountsAsUser"))
    }

    @Test
    fun `空字符串视为未指定类型`() {
        assertNull(AccountQuery.pickType(listOf(descriptor, ""), "getAccountsAsUser"))
    }
}
