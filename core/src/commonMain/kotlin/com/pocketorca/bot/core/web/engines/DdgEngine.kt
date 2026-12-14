package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.HtmlText
import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebErrors
import com.pocketorca.bot.core.web.WebLimit
import com.pocketorca.bot.core.web.WebLookupError
import com.pocketorca.bot.core.web.WebSearchPort
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText

/**
 * DDG html 引擎（任务书 §1 L3 海外 failover，1214 外网实测 10 条真结果）。
 *
 * 关键事实（1214 实测，勿再议）：
 *  - 国内裸连必死（超时，GFW），failover 语义下探测成本低，海外用户自动冗余；
 *  - 结果链接格式 `//duckduckgo.com/l/?uddg=<urlencoded>`，必须 URL 解码才是真链接；
 *  - 解析是纯函数 [parse]，单测离线跑 fixture。
 */
class DdgEngine(private val http: HttpClient) : WebSearchPort {

    override suspend fun search(query: String, limit: Int): List<SearchHit> {
        val html = try {
            http.get(buildUrl(query)) {
                header("User-Agent", BingEngine.DESKTOP_UA)
                header("Accept-Language", "zh-CN,zh;q=0.9")
                header("Accept", "text/html,application/xhtml+xml")
            }.bodyAsText()
        } catch (t: Throwable) {
            throw WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "连不上搜索服务")
        }
        val page = if (html.length > WebLimit.MAX_HTML_CHARS) html.take(WebLimit.MAX_HTML_CHARS) else html
        val hits = parse(page, limit)
        if (hits.isEmpty()) classifyEmpty(page)
        return hits
    }

    companion object {

        fun buildUrl(query: String): String =
            "https://html.duckduckgo.com/html/?" + "q=" + HtmlText.urlEncode(query)

        private val RESULT_A = Regex("(?is)<a\\b[^>]*class\\s*=\\s*\"[^\"]*result__a[^\"]*\"[^>]*>(.*?)</a>")
        private val HREF = Regex("href\\s*=\\s*\"([^\"]+)\"")
        private val SNIPPET = Regex("(?is)<a\\b[^>]*class\\s*=\\s*\"[^\"]*result__snippet[^\"]*\"[^>]*>(.*?)</a>")
        private val ANOMALY = Regex("(?i)anomaly|challenge|unusual traffic")

        /** 纯解析：result__a 锚 → uddg 参数 URL 解码 → result__snippet 摘要。 */
        fun parse(html: String, limit: Int = WebLimit.SEARCH_LIMIT): List<SearchHit> {
            val out = ArrayList<SearchHit>()
            val seen = HashSet<String>()
            val snippets = SNIPPET.findAll(html).map { HtmlText.clean(it.groupValues[1]) }.toList()
            var si = 0
            for (a in RESULT_A.findAll(html)) {
                if (out.size >= limit) break
                val href = HREF.find(a.value)?.groupValues?.get(1) ?: continue
                val url = realUrl(href) ?: continue
                if (!seen.add(url)) continue
                val title = HtmlText.clean(a.groupValues[1])
                if (title.length < 4) continue
                val snippet = snippets.getOrNull(si).orEmpty()
                si++
                out.add(SearchHit(title, url, snippet))
            }
            return out
        }

        /**
         * `//duckduckgo.com/l/?uddg=<urlencoded>` → 真链接；已是直链的原样返回。
         * 跳转参数缺失/解码失败 → null（丢块）。
         */
        fun realUrl(href: String): String? {
            val h = if (href.startsWith("//")) "https:$href" else href
            if (!h.contains("duckduckgo.com/l/")) {
                return if (h.startsWith("http", ignoreCase = true) && h.length <= WebLimit.MAX_URL_CHARS) h else null
            }
            val idx = h.indexOf("uddg=")
            if (idx < 0) return null
            val enc = h.substring(idx + 5)
            val end = enc.indexOf('&')
            val raw = if (end >= 0) enc.substring(0, end) else enc
            val decoded = HtmlText.urlDecode(raw)
            return decoded.takeIf { it.startsWith("http", ignoreCase = true) && it.length <= WebLimit.MAX_URL_CHARS }
        }

        /** 块数 0 时按页面特征给可解释错误。 */
        fun classifyEmpty(html: String): Nothing {
            if (ANOMALY.containsMatchIn(html)) {
                throw WebLookupError(WebErrors.SEARCH_BLOCKED, "搜索暂时被限制")
            }
            throw WebLookupError(WebErrors.SEARCH_PARSE_FAILED, "搜索结果结构不识别")
        }
    }
}
