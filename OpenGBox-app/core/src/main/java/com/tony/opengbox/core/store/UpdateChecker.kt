package com.tony.opengbox.core.store

import com.tony.opengbox.core.engine.model.InstalledApp

/**
 * 更新检查（纯逻辑）。
 *
 * 数据来源是"目录里的版本"与"容器登记表里的版本"，因此不依赖任何商店协议：
 * 目录一刷新，比较一遍就知道谁该更新。
 *
 * 规则（与 Play 的直觉一致）：
 * - 容器里没有 → [UpdateKind.NEW]
 * - `catalog.versionCode > installed.versionCode` → [UpdateKind.UPDATE]
 * - 否则（含相等与更旧）→ [UpdateKind.UP_TO_DATE]
 *
 * 多开实例以 **1 号实例**为基准（副本跟主实例同版本最直观）。
 */
enum class UpdateKind { NEW, UPDATE, UP_TO_DATE }

data class UpdateItem(
    val app: StoreApp,
    val installedVersionCode: Long?,
    val kind: UpdateKind,
) {
    val hasUpdate: Boolean get() = kind == UpdateKind.UPDATE
    val isNew: Boolean get() = kind == UpdateKind.NEW
}

object UpdateChecker {

    fun plan(catalog: List<StoreApp>, installed: List<InstalledApp>): List<UpdateItem> {
        val installedByPkg = installed
            .groupBy { it.packageName }
            .mapValues { (_, list) -> list.minBy { it.instanceId }.versionCode }

        return catalog.map { app ->
            val current = installedByPkg[app.packageName]
            val kind = when {
                current == null -> UpdateKind.NEW
                app.versionCode > current -> UpdateKind.UPDATE
                else -> UpdateKind.UP_TO_DATE
            }
            UpdateItem(app, current, kind)
        }
    }

    /** 需要动作的条目（新装 + 可更新）。 */
    fun actionable(items: List<UpdateItem>): List<UpdateItem> =
        items.filter { it.kind != UpdateKind.UP_TO_DATE }
}
