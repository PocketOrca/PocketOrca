package com.pocketorca.bot.core.agent

/**
 * D1-T3：一次 run 的硬预算（参照 pydantic-ai UsageLimits 语义：每项可关）。
 *
 * 病根（FIX-DISCIPLINE-1215 T3）：除 MAX_ROUNDS=16 外没有任何硬预算——
 * 工具调用总数、总时长、token 都不设限，模型只要每轮换着参数就能一路跑满 16 轮。
 *
 * 检查点：每轮开始与每个工具调用前；超限由 AgentLoopRunner 走 emitTool（状态行，
 * 不进正文）→ auditFinal → done(200) 收工。maxRounds 与 AgentLoopRunner.maxRounds
 * 二者取小（测试兼容：旧注入 maxRounds 的用例继续有效）。
 */
class RunBudget(
    /** 轮数上限（16，与旧行为一致）。 */
    val maxRounds: Int = AgentLoop.MAX_ROUNDS,
    /** 工具调用次数上限（真执行 + 回放都计）。 */
    val maxToolCalls: Int = 24,
    /** 总时长上限（毫秒）；<=0 关闭。 */
    val maxWallMs: Long = 300_000,
    /** 总 token 上限；<=0 关闭（当前 prompt token 上报不稳定，默认关）。 */
    val maxTotalTokens: Int = 0,
) {
    /** 轮数超限返回提示文案，否则 null。 */
    fun checkRounds(round: Int): String? =
        if (round >= maxRounds) "轮数" else null

    /** 工具调用超限返回提示文案，否则 null（used = 已发生的调用数，含回放）。 */
    fun checkToolCalls(used: Int): String? =
        if (maxToolCalls > 0 && used >= maxToolCalls) "工具调用数（$used/$maxToolCalls）" else null

    /** 时长超限返回提示文案，否则 null。 */
    fun checkWall(elapsedMs: Long): String? =
        if (maxWallMs > 0 && elapsedMs >= maxWallMs) "总时长（${elapsedMs}ms/$maxWallMs）" else null

    /** token 超限返回提示文案，否则 null。 */
    fun checkTokens(total: Int): String? =
        if (maxTotalTokens > 0 && total >= maxTotalTokens) "token 总量（$total/$maxTotalTokens）" else null
}
