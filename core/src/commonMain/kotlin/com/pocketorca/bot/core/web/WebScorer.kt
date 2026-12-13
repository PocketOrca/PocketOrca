package com.pocketorca.bot.core.web

// 打分：0.50*相关性 + 0.20*权威 + 0.15*完整度 + 0.15*新鲜度 - 垃圾惩罚
// 权重与阈值来自 1213 真实查询实测（见 SPEC §4），改一处必须重测并更新 SPEC。

object WebScorer {

    private val LATIN = Regex("[a-z0-9][a-z0-9+\\-.#]*")
    private val CJK = Regex("[\\u4e00-\\u9fff]")
    private val DATE = Regex("(20\\d{2})[-年./](\\d{1,2})")

    /** 权威域名（后缀匹配）。命中 1.0，否则 0.4。 */
    private val AUTHORITY = listOf(
        "wikipedia.org", "gov.cn", "github.com", "gitlab.com", "jetbrains.com",
        "developer.android.com", "kotlinlang.org", "stackoverflow.com", "npmjs.com",
        "pypi.org", "zhihu.com", "36kr.com", "ithome.com", "sspai.com",
        "sina.com.cn", "163.com", "autohome.com.cn", "pcauto.com.cn", "pconline.com.cn",
        "mi.com", "huawei.com", "apple.com",
    )

    data class Detail(
        val relevance: Double,
        val authority: Double,
        val completeness: Double,
        val freshness: Double,
        val junk: Double,
        val chars: Int,
    )

    data class Scored(val hit: SearchHit, val text: String?, val score: Double)

    fun score(query: String, hit: SearchHit, text: String?): Pair<Double, Detail> {
        val (latin, grams) = terms(query)
        val title = hit.title.lowercase()
        // E-3：抓不到正文时以搜索摘要参与相关性，否则「摘要兜底」在标题不匹配的长句查询上
        // 分数恒低于 MIN_SCORE，直接变成 FETCH_ALL_FAILED（1213 对账实测）。
        val body = (text ?: hit.snippet).take(4000).lowercase()

        var hits = 0.0
        var total = 0.0
        for (t in latin + grams) {
            total += 1.0
            hits += when {
                title.contains(t) -> 1.0
                body.contains(t) -> 0.6
                else -> 0.0
            }
        }
        val relevance = if (total == 0.0) 0.0 else hits / total

        val host = UrlGuard.host(hit.url).orEmpty()
        val authority = if (AUTHORITY.any { host == it || host.endsWith(".$it") }) 1.0 else 0.4

        val n = text?.length ?: 0
        val completeness = when {
            n in 400..20_000 -> 1.0
            n in 150..399 -> 0.6
            n > 20_000 -> 0.7
            else -> 0.2
        }

        var freshness = 0.5
        DATE.find(hit.snippet + " " + (text?.take(800) ?: ""))?.let {
            val year = it.groupValues[1].toIntOrNull() ?: 0
            freshness = when {
                year >= 2025 -> 1.0
                year == 2024 -> 0.8
                year > 0 -> 0.4
                else -> 0.5
            }
        }

        var junk = 0.0
        if (Regex("/raw/|\\.md(\\?|$)").containsMatchIn(hit.url)) junk += 0.35
        if (hit.title.startsWith("[//]:") || hit.title.startsWith("#") || hit.title.startsWith("*")) junk += 0.30
        if (hit.title.length < 6) junk += 0.10

        val raw = 0.50 * relevance + 0.20 * authority + 0.15 * completeness + 0.15 * freshness - junk
        val s = (raw.coerceIn(0.0, 1.0) * 1000).toInt() / 1000.0
        return s to Detail(relevance, authority, completeness, freshness, junk, n)
    }

    /** 查询词 → (拉丁词, 中文 2-gram)。2-gram 是中文分词的最省事等价物，实测够用。 */
    fun terms(query: String): Pair<List<String>, List<String>> {
        val q = query.lowercase()
        val latin = LATIN.findAll(q).map { it.value }.toList()
        val cjk = CJK.findAll(q).map { it.value }.toList()
        val grams = if (cjk.size >= 2) cjk.windowed(2) { it.joinToString("") } else cjk
        return latin.toSet().toList() to grams.toSet().toList()
    }
}
