package com.pocketorca.bot.core.web

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * W1 新鲜度地基（WEB-RESEARCH 任务书 §5）：
 *  - WebScorer 注入 nowMs + 衰减表（<7d=1.0 / <30d=0.9 / <180d=0.6 / <1y=0.4 / ≥1y=0.2 / 无日期=0.5）；
 *  - 时效型判定与补年份（Clock 注入）；
 *  - BingEngine qft=interval"7" 时效参数。
 * now 固定 2026-12-14（Asia/Shanghai）。
 */
class FreshnessW1Test {

    // 2026-12-14 12:00 CST（实测算出）
    private val NOW = 1_797_220_800_000L

    private fun hit(url: String, snippet: String = "", title: String = "测试标题足够长") =
        SearchHit(title, url, snippet)

    @Test
    fun decayTiersByPageDate() {
        // <7d：2026-12-10 → 1.0
        assertEquals(1.0, WebScorer.freshness(hit("https://a.com/x", "发布于 2026-12-10"), null, NOW))
        // <30d：2026-11-20 → 0.9
        assertEquals(0.9, WebScorer.freshness(hit("https://a.com/x", "发布于 2026-11-20"), null, NOW))
        // <180d：2026-08-01 → 0.6
        assertEquals(0.6, WebScorer.freshness(hit("https://a.com/x", "发布于 2026-08-01"), null, NOW))
        // <1y：2026-03-01 → 0.4
        assertEquals(0.4, WebScorer.freshness(hit("https://a.com/x", "发布于 2026-03-01"), null, NOW))
        // ≥1y：2025-05-01 → 0.2（旧实现 year>=2025 一刀切 1.0，正是本次病灶）
        assertEquals(0.2, WebScorer.freshness(hit("https://a.com/x", "发布于 2025-05-01"), null, NOW))
    }

    @Test
    fun noDateFallsBackToUrlThenHalf() {
        // 页面无日期，URL 带 /2026/12/08 → 1.0
        assertEquals(1.0, WebScorer.freshness(hit("https://a.com/2026/12/08/post"), null, NOW))
        // 都没有 → 0.5
        assertEquals(0.5, WebScorer.freshness(hit("https://a.com/post"), null, NOW))
    }

    @Test
    fun latestDateWinsAcrossSnippetAndBody() {
        // snippet 2024-01-01，正文 2026-12-12 → 取最新 → 1.0
        val body = "旧文 2024-01-01。更新：2026-12-12 数据发布。"
        assertEquals(1.0, WebScorer.freshness(hit("https://a.com/x", "发布于 2024-01-01"), body, NOW))
    }

    @Test
    fun scoreWeightsShiftRelevanceToFreshness() {
        // 同 query、同正文，只有日期不同：新文必须压过 2025 旧文（旧实现打平）。
        val q = "美联储 利率"
        val fresh = hit("https://a.com/fresh", "美联储 2026-12-10 利率决议", "美联储最新利率决议 2026")
        val stale = hit("https://a.com/stale", "美联储 2025-03-02 利率决议", "美联储最新利率决议 2026")
        val text = "美联储利率 ".repeat(60)
        val (sf, _) = WebScorer.score(q, fresh, text, NOW)
        val (ss, _) = WebScorer.score(q, stale, text, NOW)
        assertTrue(sf > ss, "fresh=$sf stale=$ss")
        // 权重实值：全命中+权威+完整+新鲜=1.0 → 0.40+0.20+0.15+0.25=1.0
        // 注：terms() 的中文 2-gram 跨空格（「储 利」→「储利」），标题须无空格才能全命中（既有行为）。
        val perfect = hit("https://wikipedia.org/x", "美联储 利率 2026-12-10", "美联储利率决议报告")
        val (s, d) = WebScorer.score(q, perfect, "美联储利率 ".repeat(85), NOW)
        assertEquals(1.0, s)
    }

    @Test
    fun timeSensitiveDetection() {
        for (w in listOf("最新", "新闻", "利率", "价格", "今天", "现在", "天气")) {
            assertTrue(WebSearchTool.isTimeSensitive(w + " XX"), w)
        }
        assertFalse(WebSearchTool.isTimeSensitive("重庆 火锅 推荐"))
        assertFalse(WebSearchTool.isTimeSensitive(""))
    }

    @Test
    fun yearAppendedOnlyForTimeSensitiveWithoutYear() {
        assertEquals("美联储 最新 利率 2026", WebSearchTool.addYearIfTimeSensitive("美联储 最新 利率", NOW))
        // 已带年份不重复补
        assertEquals("美联储 2026 利率", WebSearchTool.addYearIfTimeSensitive("美联储 2026 利率", NOW))
        // 非时效型不补
        assertEquals("重庆 火锅 推荐", WebSearchTool.addYearIfTimeSensitive("重庆 火锅 推荐", NOW))
        // vc66：长句（>3 段）不无脑补年份
        assertEquals("华为最新旗舰手机 多少钱", WebSearchTool.addYearIfTimeSensitive("华为最新旗舰手机 多少钱", NOW))
    }
}
