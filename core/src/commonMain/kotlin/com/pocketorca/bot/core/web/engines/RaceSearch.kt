package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebErrors
import com.pocketorca.bot.core.web.WebLookupError
import com.pocketorca.bot.core.web.WebSearchPort
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select

/**
 * 时效型查询并行竞速（vc54）：百度/搜狗两个上游索引双发，谁先返回**且过相关性
 * 硬校验**谁赢，另一路立即取消——把最坏「串行烧完整条链」从 2×超时压到 1×超时
 * （1215 立项：手机 15s 总预算里串行 failover 太贵）。
 *
 * 边界（勿混）：
 *  - 只给 TIME 意图查询用（WebResearchTool fanout 后的时效子查询），实体型仍走
 *    SearchRegistry 串行链——双发翻倍流量，实体型不值得；
 *  - 「有效」判定与 SearchRegistry 同一函数 [SearchRegistry.relevant]（200 带垃圾
 *    与失败同等对待，vc50/vc51 口径）；
 *  - 两路都无效 → 抛最后一个错误，调用方（runPipeline 的 try/catch）如实跳过该子查询。
 *
 * 熔断不接 EngineHealth：竞速层每次调用都是双发自愈，无跨查询状态。
 */
class RaceSearch(
    private val primary: WebSearchPort,
    private val secondary: WebSearchPort,
    private val diag: (String) -> Unit = {},
) : WebSearchPort {

    override suspend fun search(query: String, limit: Int): List<SearchHit> = coroutineScope {
        val d1 = async(start = CoroutineStart.LAZY) { runCatching { primary.search(query, limit) } }
        val d2 = async(start = CoroutineStart.LAZY) { runCatching { secondary.search(query, limit) } }
        // LAZY + onAwait：select 触发启动，输的那路在胜者出现后 cancel——未胜出方不发后续请求体?（已在飞行中则中断）
        val pending = mutableListOf(d1 to PRIMARY, d2 to SECONDARY)
        var lastErr: Throwable? = null
        while (pending.isNotEmpty()) {
            val (res, name) = select {
                for ((d, n) in pending) {
                    d.onAwait { it to n }
                }
            }
            pending.removeAll { it.second == name }
            val hits = res.getOrNull()
            if (hits != null && hits.isNotEmpty() && SearchRegistry.relevant(query, hits)) {
                for ((d, _) in pending) d.cancel()
                diag("race win=$name q=${query.take(40)}")
                return@coroutineScope hits
            }
            lastErr = res.exceptionOrNull()
                ?: WebLookupError(WebErrors.SEARCH_EMPTY, "「$name」无相关结果")
        }
        throw lastErr ?: WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "竞速两路都不可用")
    }

    companion object {
        const val PRIMARY = "baidu"
        const val SECONDARY = "sogou"
    }
}
