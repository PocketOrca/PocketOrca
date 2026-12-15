package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.HtmlText
import com.pocketorca.bot.core.web.WebSearchTool
import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebLimit
import com.pocketorca.bot.core.web.WebLookupError
import com.pocketorca.bot.core.web.WebSearchPort
import com.pocketorca.bot.core.web.WebErrors
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText

/**
 * cn.bing.com 直连引擎（模块 E 主引擎，零 key / 零端口）。
 *
 * 解析是纯函数 [parse]（String → List<SearchHit>），单测离线跑 fixture；
 * [search] 只负责 HTTP + 错误分类，便于对拍与排障。
 */
class BingEngine(private val http: HttpClient) : WebSearchPort {

    override suspend fun search(query: String, limit: Int): List<SearchHit> {
        val html = try {
            http.get(buildUrl(query, WebSearchTool.isTimeSensitive(query))) {
                header("User-Agent", DESKTOP_UA)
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

        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0 Safari/537.36"

        // W1 时效型主参数（1214 实测：qft=interval"7" 结果自带真实近期日期，正好喂新鲜度打分）。
        // news 垂直已判死（302→JS 渲染页零卡片），勿再走。
        const val QFT_RECENT = "&qft=interval%3d%227%22"

        fun buildUrl(query: String, timeSensitive: Boolean = false): String =
            "https://cn.bing.com/search?q=" + HtmlText.urlEncode(query) +
                "&setlang=zh-CN&mkt=zh-CN&adlt=strict" +
                (if (timeSensitive) QFT_RECENT else "")

        private val LI_TAG = Regex("(?i)<li\\b[^>]*>")
        private val LI_ANY = Regex("(?i)</?li\\b[^>]*>")
        private val CLASS_ATTR = Regex("(?i)class\\s*=\\s*\"([^\"]*)\"")
        private val H2 = Regex("(?is)<h2[^>]*>(.*?)</h2>")
        private val ANCHOR = Regex("(?is)<a\\b[^>]*href\\s*=\\s*\"([^\"]+)\"[^>]*>(.*?)</a>")
        private val P_TAG = Regex("(?is)<p\\b[^>]*>(.*?)</p>")
        private val P_CLASS = Regex("(?is)<p\\b[^>]*class\\s*=\\s*\"([^\"]*)\"[^>]*>(.*?)</p>")

        private val CAPTCHA = Regex("(?i)captcha|验证码|滑动验证|verify you are human|unusual traffic")
        private val NO_RESULT = Regex("(?i)没有与此相关的结果|no results|找不到与此相关的结果")

        /** 纯解析：容错扫描 `<li class="b_algo">`（精确 class token，排除 b_algoReadMore）。
         *  vc54：尾部清洗统一走 HitClean（URL 去参 + 标题 8-gram 去重 + 模式垃圾）。 */
        fun parse(html: String, limit: Int = WebLimit.SEARCH_LIMIT): List<SearchHit> {
            val raw = ArrayList<SearchHit>()
            for (block in blocks(html)) {
                if (raw.size >= limit * 2) break
                if ("b_ad" in block.tokens || "b_adProvider" in block.tokens) continue
                val title = titleOf(block.text) ?: continue
                if (title.length < 4) continue
                val url = urlOf(block.text) ?: continue
                raw.add(SearchHit(title, url, snippetOf(block.text)))
            }
            return HitClean.clean(raw, limit)
        }

        /** 块数 0 时按页面特征给可解释错误，绝不静默返回空。 */
        fun classifyEmpty(html: String): Nothing {
            val low = html.lowercase()
            if (CAPTCHA.containsMatchIn(low)) {
                throw WebLookupError(WebErrors.SEARCH_BLOCKED, "搜索暂时被限制")
            }
            if (NO_RESULT.containsMatchIn(low)) {
                throw WebLookupError(WebErrors.SEARCH_EMPTY, "没搜到相关内容")
            }
            throw WebLookupError(WebErrors.SEARCH_PARSE_FAILED, "搜索结果结构不识别")
        }

        /** 返回带 b_algo（精确 token）的 li 块内容。 */
        fun blocks(html: String): List<Block> {
            val result = ArrayList<Block>()
            for (m in LI_TAG.findAll(html)) {
                val tokens = classTokens(m.value)
                if ("b_algo" !in tokens) continue
                val end = blockEnd(html, m.range.last + 1)
                result.add(Block(tokens, html.substring(m.range.last + 1, end)))
            }
            return result
        }

        data class Block(val tokens: List<String>, val text: String)

        private fun blockEnd(html: String, from: Int): Int {
            var depth = 1
            for (t in LI_ANY.findAll(html, from)) {
                depth += if (t.value.startsWith("</")) -1 else 1
                if (depth == 0) return t.range.first
            }
            return html.length
        }

        private fun classTokens(tag: String): List<String> =
            CLASS_ATTR.find(tag)?.groupValues?.get(1)
                ?.split(' ', '\t', '\n')?.filter { it.isNotEmpty() } ?: emptyList()

        private fun titleOf(block: String): String? {
            val h2 = H2.find(block)?.groupValues?.get(1) ?: return null
            val a = ANCHOR.find(h2) ?: return null
            return HtmlText.clean(a.groupValues[2]).ifEmpty { null }
        }

        private fun urlOf(block: String): String? {
            for (a in ANCHOR.findAll(block)) {
                val href = HtmlText.decode(a.groupValues[1])
                if (!href.startsWith("http", ignoreCase = true)) continue
                // 跳转链（bing.com/ck/）实测当前不出现；出现即丢块，v0.1.x 再做 u=a1 base64 解码。
                if (href.contains("bing.com/ck/")) continue
                if (href.length > WebLimit.MAX_URL_CHARS) continue
                return href
            }
            return null
        }

        private fun snippetOf(block: String): String {
            for (m in P_CLASS.findAll(block)) {
                if (!m.groupValues[1].contains("b_lineclamp")) continue
                val t = HtmlText.clean(m.groupValues[2])
                if (t.isNotEmpty()) return t
            }
            for (m in P_TAG.findAll(block)) {
                val t = HtmlText.clean(m.groupValues[1])
                if (t.length >= 20) return t
            }
            return ""
        }
    }
}
