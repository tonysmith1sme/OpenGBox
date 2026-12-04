package com.tony.opengbox.core.engine.systemservice

/**
 * 语义化优先级（纯逻辑，可单测）。
 *
 * R9 给四个服务挂了观察层，拿到了调用计数。**下一步该把哪个服务从"观察"升级成"语义改写"？**
 * 不能凭感觉，用两条可量化的依据：
 *
 * 1. **被调频率**（观察层计数）：调得多的服务，改写收益大；
 * 2. **改写风险**（本表内置）：改写错了的后果差别很大 ——
 *    `package` 改错会让所有应用装不上/查不到包，`location` 改错只是定位漂移。
 *
 * 打分 = log2(调用次数+1) × (1 / 风险系数)，风险系数 1（低）~4（高）。
 * 用 log 是为了避免"某个服务被刷了几万次"直接压倒风险判断。
 */
object SemanticPriority {

    /** 改写风险的定性档位。 */
    enum class Risk(val weight: Double, val note: String) {
        LOW(1.0, "改错只影响单一功能（如定位漂移）"),
        MEDIUM(2.0, "改错会让部分 API 返回异常（如 telephony）"),
        HIGH(4.0, "改错会让应用装不上/查不到包（如 package/user）"),
    }

    data class Candidate(
        val service: String,
        val calls: Int,
        val risk: Risk,
        val score: Double,
    )

    /** 每个服务的改写风险（依据：GBox `p000` 里该服务的实现复杂度 + 依赖面）。 */
    val RISK: Map<String, Risk> = mapOf(
        "package" to Risk.HIGH,
        "user" to Risk.HIGH,
        "telephony" to Risk.MEDIUM,
        "location" to Risk.LOW,
    )

    fun riskOf(service: String): Risk = RISK[service] ?: Risk.MEDIUM

    /** 打分：调用越多越优先，风险越高越靠后。 */
    fun score(calls: Int, risk: Risk): Double {
        val safeCalls = calls.coerceAtLeast(0)
        val weight = kotlin.math.ln(safeCalls.toDouble() + 1.0) / kotlin.math.ln(2.0)
        return weight / risk.weight
    }

    /**
     * @param counts 观察层计数（服务名 → 调用次数）
     * @return 按分数降序的候选列表（只包含 counts 里出现且风险表有记录的服务）
     */
    fun rank(counts: Map<String, Int>): List<Candidate> =
        counts
            .filterKeys { it in RISK }
            .map { (service, calls) ->
                val risk = riskOf(service)
                Candidate(service, calls, risk, score(calls, risk))
            }
            .sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.service })

    /** 一行建议（日志/设置页用）。 */
    fun recommend(counts: Map<String, Int>): String {
        val top = rank(counts).firstOrNull() ?: return "暂无观察数据，无法决定语义化顺序"
        return "建议先语义化 ${top.service}（调用 ${top.calls}，风险 ${top.risk.name}，评分 ${"%.2f".format(top.score)}）"
    }
}
