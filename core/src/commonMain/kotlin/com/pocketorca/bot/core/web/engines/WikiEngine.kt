package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import com.pocketorca.bot.core.web.HtmlText
import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebErrors
import com.pocketorca.bot.core.web.WebLookupError
import com.pocketorca.bot.core.web.WebSearchPort
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText

/**
 * 维基百科兜底引擎（MediaWiki `list=search`，免 key）。
 *
 * 只在 Bing 无可用结果时被 [FallbackSearch] 调用（见 E-10 口径：不判断「百科特征」，
 * 统一作为空结果兜底）。摘要带 `<span class="searchmatch">`，需剥标签解实体。
 */
class WikiEngine(private val http: HttpClient) : WebSearchPort {

    override suspend fun search(query: String, limit: Int): List<SearchHit> {
        val text = try {
            http.get(buildUrl(query, limit.coerceIn(1, 10))) {
                header("User-Agent", "PocketOrca/0.1 (search fallback)")
                header("Accept-Language", "zh-CN,zh;q=0.9")
            }.bodyAsText()
        } catch (t: Throwable) {
            throw WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "连不上维基百科")
        }
        return parse(text, limit)
    }

    companion object {

        fun buildUrl(query: String, limit: Int = 6): String =
            "https://zh.wikipedia.org/w/api.php?action=query&list=search&format=json&utf8=1" +
                "&srlimit=$limit&srsearch=" + HtmlText.urlEncode(query)

        /** 纯函数：MediaWiki JSON → 命中列表；结构不对返回空（由调用方决定是否报错）。 */
        fun parse(json: String, limit: Int): List<SearchHit> {
            val root = runCatching { parseJson(json) as? JObj }.getOrNull() ?: return emptyList()
            val arr = root.optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
            val out = ArrayList<SearchHit>()
            for (i in 0 until arr.length()) {
                if (out.size >= limit) break
                val o = arr.optJSONObject(i) ?: continue
                val title = o.optString("title").trim()
                if (title.isEmpty()) continue
                val snippet = HtmlText.clean(o.optString("snippet"))
                val url = "https://zh.wikipedia.org/wiki/" + HtmlText.urlEncode(title.replace(' ', '_'))
                out.add(SearchHit(title, url, snippet))
            }
            return out
        }
    }
}
