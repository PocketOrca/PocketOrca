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
 * 百度移动 UA 引擎（任务书 §1 L2，1214 实测：免 key 可用且结果新鲜）。
 *
 * 关键事实（1214 外网实测，勿用桌面 UA——桌面必死验证码）：
 *  - 真链接藏在 `"mu":"…"` JSON 字段里，不是 `<a href>`；
 *  - mu 值是 JSON 转义串（`\/` = `/`），解析后要还原；
 *  - 约 13/22 条是 ikan.baidu.com 自家域 → 打分层由 WebScorer 垃圾惩罚降权（不在引擎层丢弃）。
 *
 * 解析是纯函数 [parse]（String → List<SearchHit>），单测离线跑 fixture；
 * [search] 只负责 HTTP + 错误分类。
 */
class BaiduEngine(private val http: HttpClient) : WebSearchPort {

    override suspend fun search(query: String, limit: Int): List<SearchHit> {
        val html = try {
            http.get(buildUrl(query)) {
                header("User-Agent", MOBILE_UA)
                header("Accept-Language", "zh-CN,zh;q=0.9")
                header("Accept", "text/html,application/xhtml+xml")
            }.bodyAsText()
        } catch (t: Throwable) {
            throw WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "连不上搜索服务")
        }
        val page = if (html.length > WebLimit.MAX_HTML_CHARS) html.take(WebLimit.MAX_HTML_CHARS) else html
        val hits = parse(page, limit)
        if (hits.isNotEmpty() && hits.count { FEEDBACK_JUNK.containsMatchIn(it.title) || FEEDBACK_JUNK.containsMatchIn(it.url) } * 2 > hits.size) {
            // 多数条目是反馈位垃圾 → 当空结果走 failover（vc50）
            classifyEmpty(page)
        }
        if (hits.isEmpty()) classifyEmpty(page)
        return hits
    }

    companion object {

        /** 桌面 UA 必死（验证码/滑块），只走移动 UA（1214 实测定案）。 */
        const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; SM-S931U) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

        fun buildUrl(query: String): String =
            "https://www.baidu.com/s?wd=" + HtmlText.urlEncode(query) + "&rn=10&mobile=1"

        /** `"mu":"…"`（JSON 转义串）与 `"title":"…"` 按文档顺序成对抽取。 */
        private val MU = Regex("\"mu\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        private val TITLE = Regex("\"title\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
        private val DESC = Regex("\"(?:desc|abstract)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")

        private val CAPTCHA = Regex("百度安全验证|wappass.baidu.com|验证码")

        /** vc49 实测：中英混合/纯英文查询百度移动版返回「您遇到了什么问题」反馈页垃圾（mu 条目
         *  全是 baijiahao/recommend_list 反馈位），必须判失败走 failover，不能吞下。 */
        private val FEEDBACK_JUNK = Regex("您遇到了什么问题|内容反馈")

        /** 纯解析：mu 链接 + 同索引的 title/desc 配对（百度结果为 JSON 数组，三字段按条目对齐）。
         *  vc54：尾部清洗统一走 HitClean（归一/去参/双去重/模式垃圾），见该类文档迁移注记。 */
        fun parse(html: String, limit: Int = WebLimit.SEARCH_LIMIT): List<SearchHit> {
            val titles = TITLE.findAll(html).map { unescape(it.groupValues[1]) }.toList()
            val descs = DESC.findAll(html).map { unescape(it.groupValues[1]) }.toList()
            val raw = ArrayList<SearchHit>()
            for ((i, m) in MU.findAll(html).withIndex()) {
                if (raw.size >= limit * 2) break
                val url = unescape(m.groupValues[1])
                if (!url.startsWith("http", ignoreCase = true)) continue
                if (url.length > WebLimit.MAX_URL_CHARS) continue
                val title = titles.getOrNull(i)?.trim().orEmpty()
                if (title.length < 4) continue
                raw.add(SearchHit(title, url, descs.getOrNull(i).orEmpty()))
            }
            return HitClean.clean(raw, limit)
        }

        /** JSON 转义还原（只处理引擎实测遇到的形态：\/ 与 \"，其余留给实体解码）。 */
        private fun unescape(s: String): String =
            s.replace("\\/", "/").replace("\\\"", "\"")

        /** 块数 0 时按页面特征给可解释错误。 */
        fun classifyEmpty(html: String): Nothing {
            if (CAPTCHA.containsMatchIn(html)) {
                throw WebLookupError(WebErrors.SEARCH_BLOCKED, "搜索暂时被限制")
            }
            throw WebLookupError(WebErrors.SEARCH_PARSE_FAILED, "搜索结果结构不识别")
        }
    }
}
