package com.pocketorca.bot.core.web

import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime

// 打分：0.40*相关性 + 0.20*权威 + 0.15*完整度 + 0.25*新鲜度 - 垃圾惩罚
// 权重与新鲜度衰减表来自 1214 WEB-RESEARCH 任务书 W1（relevance 0.50→0.40、freshness 0.15→0.25，
// 根因=旧实现 year>=2025 一刀切致 2025 旧文与昨日新闻打平）。改一处必须重测并更新 SPEC。

object WebScorer {

    private val LATIN = Regex("[a-z0-9][a-z0-9+\\-.#]*")
    private val CJK = Regex("[\\u4e00-\\u9fff]")
    private val DATE = Regex("(20\\d{2})[-年./](\\d{1,2})(?:[-月./](\\d{1,2}))?")

    /** W2：自家域垃圾惩罚清单（惩罚值 JUNK_SELF_HOST）。 */
    private val SELF_HOSTS = listOf("ikan.baidu.com", "baijiahao.baidu.com")
    const val JUNK_SELF_HOST = 0.30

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

    fun score(query: String, hit: SearchHit, text: String?, nowMs: Long): Pair<Double, Detail> {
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

        val freshness = freshness(hit, text, nowMs)

        var junk = 0.0
        if (Regex("/raw/|\\.md(\\?|$)").containsMatchIn(hit.url)) junk += 0.35
        if (hit.title.startsWith("[//]:") || hit.title.startsWith("#") || hit.title.startsWith("*")) junk += 0.30
        if (hit.title.length < 6) junk += 0.10
        // W2（任务书 §1）：百度自家域（ikan 问答/baijiahao 自产内容）降权，不丢弃——
        // 1214 实测 13/22 条为 ikan.baidu.com，全丢会让百度层结果池枯竭。
        if (SELF_HOSTS.any { host == it || host.endsWith(".$it") }) junk += JUNK_SELF_HOST

        val raw = 0.40 * relevance + 0.20 * authority + 0.15 * completeness + 0.25 * freshness - junk
        val s = (raw.coerceIn(0.0, 1.0) * 1000).toInt() / 1000.0
        return s to Detail(relevance, authority, completeness, freshness, junk, n)
    }

    /**
     * 新鲜度（W1 重建）：页内最新日期（snippet+正文前 800 字全扫，取最大）距今衰减——
     * <7d=1.0 / <30d=0.9 / <180d=0.6 / <1y=0.4 / ≥1y=0.2 / 无日期=0.5；
     * 页面无日期时按 URL 年月兜底。页内日期只在月份粒度可信，按该月 1 号计龄（上限偏差一个月，档位粒度可忽略）。
     */
    fun freshness(hit: SearchHit, text: String?, nowMs: Long): Double {
        val nowDate = Instant.fromEpochMilliseconds(nowMs)
            .toLocalDateTime(TimeZone.currentSystemDefault()).date
        val nowDays = nowDate.toEpochDays()

        var latestDays = Long.MIN_VALUE
        val hay = hit.snippet + " " + (text?.take(800) ?: "")
        for (m in DATE.findAll(hay)) {
            val d = dateToDays(m) ?: continue
            if (d > latestDays) latestDays = d
        }
        if (latestDays == Long.MIN_VALUE) {
            for (m in DATE.findAll(hit.url)) {
                val d = dateToDays(m) ?: continue
                if (d > latestDays) latestDays = d
            }
            if (latestDays == Long.MIN_VALUE) return 0.5
        }
        val days = nowDays - latestDays
        return when {
            days < 7 -> 1.0
            days < 30 -> 0.9
            days < 180 -> 0.6
            days < 365 -> 0.4
            else -> 0.2
        }
    }

    /** 匹配 → epoch day。有日用日；无日落该月 1 号（月份粒度，档位偏差可忽略）。日非法回月首。 */
    private fun dateToDays(m: MatchResult): Long? {
        val y = m.groupValues[1].toIntOrNull() ?: return null
        val mo = m.groupValues[2].toIntOrNull() ?: return null
        if (mo !in 1..12) return null
        val da = m.groupValues[3].toIntOrNull()?.takeIf { it in 1..31 } ?: 1
        return try {
            kotlinx.datetime.LocalDate(y, mo, da)
                .atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds() / 86_400_000L
        } catch (e: IllegalArgumentException) {
            null
        }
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
