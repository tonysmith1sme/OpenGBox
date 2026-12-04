package com.tony.opengbox.core.engine.utils

/**
 * 引擎诊断快照（纯逻辑）。
 *
 * 上机验收时最烦的事是"状态散在四处日志里"：Hook 覆盖率、观察层挂载、服务状态、
 * transaction code 分布各打各的。这里把它们拼成**一段可复制的文本**，
 * 设置页一键复制 / `Logger.i` 一次打印 / 贴进 issue 都行。
 *
 * 之所以做成纯函数（接收已计算好的行，而不是自己去读引擎）：
 * 这样才能单测格式，也不会在诊断本身出错时把引擎拖下水。
 */
object EngineDiagnostics {

    data class Sections(
        val hookCoverage: String = "",
        val observeTargets: List<String> = emptyList(),
        val installedTargets: List<String> = emptyList(),
        val failedTargets: List<String> = emptyList(),
        val serviceStates: List<String> = emptyList(),
        val codeHistogram: String = "",
        val activityThreadHosting: Boolean = false,
    )

    /** 生成快照文本。空段不会留下一行 `xxx：` 的空壳。 */
    fun snapshot(sections: Sections): String {
        val sb = StringBuilder()
        sb.appendLine("== OpenGBox 诊断快照 ==")

        if (sections.hookCoverage.isNotBlank()) {
            sb.appendLine("[Hook] ${sections.hookCoverage}")
        }

        if (sections.observeTargets.isNotEmpty()) {
            val installed = sections.installedTargets
            sb.appendLine(
                "[观察层] 目标 ${sections.observeTargets.size} 个 / 已挂 ${installed.size}：" +
                    sections.observeTargets.joinToString(",") { name ->
                        if (name in installed) "$name✓" else "$name✗"
                    },
            )
            if (sections.failedTargets.isNotEmpty()) {
                sb.appendLine("[观察层失败] ${sections.failedTargets.joinToString(",")}")
            }
        }

        if (sections.serviceStates.isNotEmpty()) {
            sb.appendLine("[guest 服务] ${sections.serviceStates.size} 个")
            sections.serviceStates.take(8).forEach { sb.appendLine("  $it") }
            if (sections.serviceStates.size > 8) {
                sb.appendLine("  …（另有 ${sections.serviceStates.size - 8} 个）")
            }
        }

        if (sections.codeHistogram.isNotBlank()) {
            sb.appendLine("[transaction] ${sections.codeHistogram}")
        }

        sb.appendLine("[ActivityThread 托管] ${if (sections.activityThreadHosting) "已接管 newActivity" else "未开启（走 ProxyActivity 路径）"}")
        return sb.toString().trimEnd()
    }

    /** 一行摘要（不想贴长文本时用）。 */
    fun brief(sections: Sections): String {
        val hooked = sections.installedTargets.size
        val targets = sections.observeTargets.size
        return "hooks=${sections.hookCoverage.ifBlank { "-" }}；观察层=$hooked/$targets；" +
            "服务=${sections.serviceStates.size}；托管=${if (sections.activityThreadHosting) "on" else "off"}"
    }
}
