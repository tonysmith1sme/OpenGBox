package com.tony.opengbox.core.engine.model

/**
 * 首页列表的排列规则（纯函数，便于单测）。
 *
 * 两个约束来自一次真实事故：用户导入 Play Store，提示"已添加"、再导入也提示"覆盖安装"，
 * 但列表一直是空的 —— 因为首页当时拿 `PresetCatalog.ALL`（预设**目录**全集）当黑名单过滤，
 * 而 `com.android.vending` 正好在目录里。
 *
 * 现在的规则：
 * - **不隐藏任何已登记的应用**（装成功了就必须看得见）；
 * - 由内置资产装进来的（microG 之类）排在后面，并带 [Entry.bundled] 标记；
 * - 其它按登记顺序（`AppRegistry` 已按安装时间倒序）原样保留。
 */
object AppListOrder {

    data class Entry(val app: InstalledApp, val bundled: Boolean)

    fun arrange(apps: List<InstalledApp>, bundledPackages: Set<String>): List<Entry> {
        if (apps.isEmpty()) return emptyList()
        val (builtin, user) = apps.partition { it.packageName in bundledPackages }
        return (user + builtin).map { Entry(it, it.packageName in bundledPackages) }
    }
}
