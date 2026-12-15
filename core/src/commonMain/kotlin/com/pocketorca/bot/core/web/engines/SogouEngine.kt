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
 * 搜狗移动引擎（vc53，1215 实测：m.sogou.com 免 key 国内直连可用）。
 *
 * 关键事实（1215 VM 裸连实测，勿重议）：
 *  - 桌面端 www.sogou.com/web 是 302 反爬墙（1213 判死即指桌面端），**只用移动端**；
 *  - 每个结果是独立的 `<script id="data-…" type="application/json">` 数据岛，
 *    字段序固定 `url → title → content → showSiteAndDate.time`，JSON 转义形态与百度相同（`\\/`= `/`）；
 *  - `showSiteAndDate.time` 是页内发布日期（如 2021-07-08），追加进 snippet 后
 *    WebScorer.freshness 能直接吃到（时效型查询的补强源）；
 *  - 页面里另有 QA 卡（problemData/qTitle，无 http url）与导航 JSON，按
 *    「url 必须以 http 开头」自然排除；
 *  - 中英品牌名不一致（海康威视↔Hikvision）实测能接上，补 vc51 硬校验的已知误杀盲区。
 *
 * 解析纯函数 [parse] 离线单测；清洗统一走 [HitClean]（vc53 共用流水线首个接入者）。
 */
class SogouEngine(private val http: HttpClient) : WebSearchPort {

    override suspend fun search(query: String, limit: Int): List<SearchHit> {
        val html = try {
            http.get(buildUrl(query)) {
                header("User-Agent", UA)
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

        /** 与百度同一移动 UA（1215 实测可用）；桌面 UA 必 302 反爬，勿改。 */
        const val UA = BaiduEngine.MOBILE_UA

        fun buildUrl(query: String): String =
            "https://m.sogou.com/web/searchList.jsp?keyword=" + HtmlText.urlEncode(query)

        /** 结果岛 url 字段（JSON 转义串）。 */
        private val URL = Regex("\"url\"\\s*:\\s*\"(http(?:[^\"\\\\]|\\\\.)*)\"")
        private val TITLE = Regex("\"title\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        private val CONTENT = Regex("\"content\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        private val TIME = Regex("\"time\"\\s*:\\s*\"(20\\d{2}-\\d{2}-\\d{2})")

        private val CAPTCHA = Regex("验证码|antispider|antirobot|请输入验证")

        /**
         * 纯解析：逐个 url 命中向后取窗口配对 title/content/time（字段序固定，
         * 1215 实测），再交 [HitClean] 归一+去重+垃圾过滤。
         * time 追加到 snippet 尾部（` 发布于 YYYY-MM-DD`），喂 WebScorer 新鲜度。
         */
        fun parse(html: String, limit: Int = WebLimit.SEARCH_LIMIT): List<SearchHit> {
            val raw = ArrayList<SearchHit>()
            for (m in URL.findAll(html)) {
                if (raw.size >= limit * 2) break // 清洗后仍超 limit 的冗余不必多抓
                val url = m.groupValues[1].replace("\\/", "/").replace("\\\"", "\"")
                if (!url.startsWith("http", ignoreCase = true)) continue
                val window = html.substring(m.range.first, minOf(m.range.first + 2_000, html.length))
                val title = TITLE.find(window)?.groupValues?.get(1).orEmpty()
                if (title.length < 4) continue // QA 卡/导航 JSON 的短 title 自然排除
                val content = CONTENT.find(window)?.groupValues?.get(1).orEmpty()
                val time = TIME.find(window)?.groupValues?.get(1).orEmpty()
                val snippet = if (time.isEmpty()) content else "$content 发布于 $time"
                raw.add(SearchHit(title, url, snippet))
            }
            return HitClean.clean(raw, limit)
        }

        /** 结果为 0 时按页面特征给可解释错误（验证页 → BLOCKED，其余 → 结构不识别）。 */
        fun classifyEmpty(html: String): Nothing {
            if (CAPTCHA.containsMatchIn(html)) {
                throw WebLookupError(WebErrors.SEARCH_BLOCKED, "搜索暂时被限制")
            }
            throw WebLookupError(WebErrors.SEARCH_PARSE_FAILED, "搜索结果结构不识别")
        }
    }
}
