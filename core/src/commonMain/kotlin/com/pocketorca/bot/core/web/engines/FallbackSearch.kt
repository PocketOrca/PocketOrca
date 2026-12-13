package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebErrors
import com.pocketorca.bot.core.web.WebLookupError
import com.pocketorca.bot.core.web.WebSearchPort

/**
 * 主引擎失败后的兜底链（E-0：Bing → 维基）。
 *
 * 只在「主引擎确实没给出可用结果」时换源：EMPTY / PARSE_FAILED / BLOCKED。
 * 网络失败（UNAVAILABLE / TIMEOUT）不换源——同一网络下换源只会把等待时间翻倍，
 * 直接如实报错（错误码由调用方映射成人话）。
 */
class FallbackSearch(
    private val primary: WebSearchPort,
    private val fallback: WebSearchPort?,
) : WebSearchPort {

    override suspend fun search(query: String, limit: Int): List<SearchHit> {
        try {
            return primary.search(query, limit)
        } catch (e: WebLookupError) {
            val switchable = e.code == WebErrors.SEARCH_EMPTY ||
                e.code == WebErrors.SEARCH_PARSE_FAILED ||
                e.code == WebErrors.SEARCH_BLOCKED
            if (!switchable) throw e
            val fb = fallback ?: throw e
            val hits = runCatching { fb.search(query, limit) }.getOrNull().orEmpty()
            if (hits.isEmpty()) throw e
            return hits
        }
    }
}
