package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.HtmlText
import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebLimit

/**
 * 共用结果清洗流水线（vc53 引入，先接 SogouEngine；Baidu/Bing 各自有被测试
 * 钉住的解析路径，迁移属后续批次——不冒进改已验收行为）。
 *
 * 五步：①字段归一 ②URL 归一去参 ③双重去重（URL 精确 + 标题 8-gram）
 * ④模式垃圾过滤 ⑤限长裁剪。全部纯函数，离线可测。
 */
object HitClean {

    /** 反馈位/验证页垃圾特征（1215 实测：百度「您遇到了什么问题」、验证码页）。 */
    private val PATTERN_JUNK = Regex("您遇到了什么问题|内容反馈|百度安全验证|安全验证|验证码")

    /** 去参白名单外的跟踪参数（保守：只删确定的跟踪键，不动业务参数）。 */
    private val STRIP_PARAMS = Regex("^(utm_[a-z_]+|spm|spm_id|share_token|share_from|vd|fr|ie|ns)$")

    /** ① 字段归一：剥 <em> 命中标记、JSON 转义还原（\\/ 与 \\\"）、HTML 实体解码、trim。 */
    fun normalizeField(s: String): String {
        var t = s.replace(Regex("</?em>"), "")
        t = t.replace("\\/", "/").replace("\\\"", "\"")
        t = HtmlText.decode(t)
        return t.trim()
    }

    /**
     * ② URL 归一（返回展示/存储用形态）：剥 fragment + 跟踪参数；
     * 全部参数被剥光且无路径外信息时收掉悬空 `?`。
     */
    fun normalizeUrl(url: String): String {
        val noFrag = url.substringBefore('#')
        val qIdx = noFrag.indexOf('?')
        if (qIdx < 0) return noFrag
        val head = noFrag.substring(0, qIdx)
        val kept = noFrag.substring(qIdx + 1)
            .split('&')
            .filter { it.isNotEmpty() && !STRIP_PARAMS.containsMatchIn(it.substringBefore('=').lowercase()) }
        return if (kept.isEmpty()) head else head + "?" + kept.joinToString("&")
    }

    /** 去重键：scheme 归一 https + 尾斜杠去掉 + 跟踪参数已剥。 */
    private fun dedupeKey(url: String): String =
        normalizeUrl(url).replace(Regex("^http://"), "https://").trimEnd('/')

    /** 标题 8-gram 集合（去空白标点后滑窗；短于 8 字返回空集=不参与相似判定）。 */
    private fun titleGrams(title: String): Set<String> {
        val t = title.replace(Regex("[\\s\\p{Punct}·…—“”‘’、，。！？：；（）【】]"), "")
        if (t.length < 8) return emptySet()
        return (0..(t.length - 8)).map { t.substring(it, it + 8) }.toSet()
    }

    /**
     * ③+④+⑤ 流水线：URL 精确去重 → 标题 8-gram 相似去重（交集/min≥0.5 判重，
     * 短标题只走 URL 判重）→ 模式垃圾过滤 → 限长裁剪。保持输入顺序，先到先得。
     */
    fun clean(hits: List<SearchHit>, limit: Int = WebLimit.SEARCH_LIMIT): List<SearchHit> {
        val out = ArrayList<SearchHit>()
        val seenUrls = HashSet<String>()
        val seenGrams = ArrayList<Set<String>>()
        for (h in hits) {
            if (out.size >= limit) break
            val title = normalizeField(h.title)
            val url = normalizeUrl(h.url)
            if (title.length < 4) continue
            if (url.length > WebLimit.MAX_URL_CHARS) continue
            if (PATTERN_JUNK.containsMatchIn(title) || PATTERN_JUNK.containsMatchIn(url)) continue
            if (!seenUrls.add(dedupeKey(h.url))) continue
            val grams = titleGrams(title)
            if (grams.isNotEmpty() && seenGrams.any { prev ->
                    val inter = prev.intersect(grams).size
                    inter * 2 >= minOf(prev.size, grams.size)
                }
            ) continue
            if (grams.isNotEmpty()) seenGrams.add(grams)
            val snippet = normalizeField(h.snippet)
            out.add(SearchHit(title, url, snippet))
        }
        return out
    }
}
