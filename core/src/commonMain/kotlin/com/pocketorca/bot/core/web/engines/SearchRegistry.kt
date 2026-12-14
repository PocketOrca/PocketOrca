package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebErrors
import com.pocketorca.bot.core.web.WebLookupError
import com.pocketorca.bot.core.web.WebSearchPort

/**
 * 四层搜索注册表（任务书 §1，1214 两轮实测定稿）：
 * L1 Bing 直连 → L2 百度移动 UA → L3 DDG html → L4 自定义端点（配置了才参与）。
 *
 * failover 规则（W2 定案，与旧 FallbackSearch 的「UNAVAILABLE 不换源」不同——
 * 任务书 §1：按序免 key 先试，L4 兜底）：任一层失败（EMPTY / PARSE_FAILED /
 * BLOCKED / UNAVAILABLE / TIMEOUT / 空结果）→ 下一层；全败抛最后一个错误
 * （无任何错误记录时 SEARCH_UNAVAILABLE）。
 */
class SearchRegistry(private val layers: List<Layer>) : WebSearchPort {

    /** 一层注册；engine 为 null = 未配置，直接跳过（如 L4 自定义端点没填）。 */
    data class Layer(val name: String, val engine: WebSearchPort?)

    override suspend fun search(query: String, limit: Int): List<SearchHit> {
        var last: WebLookupError? = null
        for (l in layers) {
            val engine = l.engine ?: continue
            try {
                val hits = engine.search(query, limit)
                if (hits.isNotEmpty()) return hits
                last = WebLookupError(WebErrors.SEARCH_EMPTY, "「${l.name}」无结果")
            } catch (e: WebLookupError) {
                last = e
            } catch (t: Throwable) {
                last = WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "「${l.name}」不可用：" + (t.message ?: t::class.simpleName))
            }
        }
        throw last ?: WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "所有搜索源都不可用")
    }
}
