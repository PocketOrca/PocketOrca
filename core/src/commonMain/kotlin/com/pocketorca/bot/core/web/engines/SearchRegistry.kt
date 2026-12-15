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
                if (hits.isEmpty()) {
                    last = WebLookupError(WebErrors.SEARCH_EMPTY, "「${l.name}」无结果")
                    continue
                }
                // vc51：相关性硬校验——Bing/百度都会返回垃圾而不报错（1215 实测：字典页/
                // 反馈页/白酒广告），「有结果」不等于「相关」；垃圾不允许当选，走下一层。
                if (!relevant(query, hits)) {
                    last = WebLookupError(WebErrors.SEARCH_EMPTY, "「${l.name}」结果与查询无关")
                    continue
                }
                return hits
            } catch (e: WebLookupError) {
                last = e
            } catch (t: Throwable) {
                last = WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "「${l.name}」不可用：" + (t.message ?: t::class.simpleName))
            }
        }
        throw last ?: WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "所有搜索源都不可用")
    }

    companion object {

        /**
         * 相关性硬校验（纯函数，vc51）：查询里存在 ≥3 字的中文片段或 ≥2 字母的英文词，
         * 任一结果的 title/snippet/url 命中其一即算相关。
         *
         * 代价：品牌英文名与中文不一致的查询（如「海康威视 财报」命中 "Hikvision"）会被
         * 误判为不相关 → 走完 failover 如实报「查不到」。两害相权：宁可查不到，不给垃圾。
         */
        fun relevant(query: String, hits: List<SearchHit>): Boolean {
            val cjkGrams = Regex("[\\u4e00-\\u9fff]{3,}").findAll(query)
                .flatMap { m -> (0..(m.value.length - 3)).map { m.value.substring(it, it + 3) } }
                .toList()
            val words = Regex("[A-Za-z]{2,}").findAll(query).map { it.value.lowercase() }.toList()
            if (cjkGrams.isEmpty() && words.isEmpty()) return true
            for (h in hits) {
                val text = (h.title + " " + h.snippet + " " + h.url).lowercase()
                if (cjkGrams.any { text.contains(it) }) return true
                // 英文：单一 ≥4 字母词命中即算（真实资料页常只含实体名），否则须 ≥2 个 ≥2 字母词
                if (words.any { it.length >= 4 && text.contains(it) }) return true
                if (words.count { text.contains(it) } >= 2) return true
            }
            return false
        }
    }
}
