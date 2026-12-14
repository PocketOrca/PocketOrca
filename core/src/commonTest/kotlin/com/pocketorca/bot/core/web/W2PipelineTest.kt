package com.pocketorca.bot.core.web

import com.pocketorca.bot.core.json.JObj
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * W2 验收（任务书 §5）：open_url 四态 + web_research 管道骨架
 * （意图分类 / 扇出≤3 / 合并去重 / 失败如实标注 / 错误码）。
 */
class W2PipelineTest {

    private val NOW = 1_797_220_800_000L // 2026-12-14 CST

    /* ---------------- open_url ---------------- */

    private class FakeFetcher(private val body: String?, private val status: Int = 200) : PageFetchPort {
        override suspend fun fetch(url: String) = FetchedPage(url, body, status)
    }

    @Test
    fun openUrlNormalPageReturnsBody() {
        val spec = OpenUrlTool.spec(FakeFetcher("这是正文内容，足够长。"))
        val out = kotlinx.coroutines.runBlocking { spec.handler(JObj().put("url", "https://a.com/page")) }
        assertTrue(out.contains("https://a.com/page"))
        assertTrue(out.contains("这是正文内容"))
    }

    @Test
    fun openUrl403SaysHumanizedFailure() {
        val spec = OpenUrlTool.spec(FakeFetcher(null, 403))
        val out = kotlinx.coroutines.runBlocking { spec.handler(JObj().put("url", "https://a.com/page")) }
        assertTrue(out.contains("打不开"))
        assertTrue(out.contains("不要编造"))
    }

    @Test
    fun openUrlPrivateNetRefused() {
        val spec = OpenUrlTool.spec(FakeFetcher("不该看到我"))
        val out = kotlinx.coroutines.runBlocking { spec.handler(JObj().put("url", "http://127.0.0.1:8080/admin")) }
        assertTrue(out.contains("不能访问内网"))
    }

    @Test
    fun openUrlTooLongRefused() {
        val spec = OpenUrlTool.spec(FakeFetcher("x"))
        val out = kotlinx.coroutines.runBlocking {
            spec.handler(JObj().put("url", "https://a.com/" + "a".repeat(10_000)))
        }
        assertTrue(out.contains("太长"))
    }

    @Test
    fun openUrlBlacklistedRefused() {
        val spec = OpenUrlTool.spec(FakeFetcher("x"))
        val blocked = WebSafety.BLOCKED_DOMAINS.firstOrNull()
        if (blocked != null) {
            val out = kotlinx.coroutines.runBlocking { spec.handler(JObj().put("url", "https://$blocked/x")) }
            assertTrue(out.contains("拦截"))
        }
    }

    /* ---------------- web_research：意图与扇出（纯函数） ---------------- */

    @Test
    fun classifyIntents() {
        assertEquals(WebResearchTool.Intent.TIME, WebResearchTool.classify("美联储 最新 利率"))
        assertEquals(WebResearchTool.Intent.CONTRAST, WebResearchTool.classify("KMP 和 Flutter 哪个好"))
        assertEquals(WebResearchTool.Intent.CONTRAST, WebResearchTool.classify("iPhone vs 安卓"))
        assertEquals(WebResearchTool.Intent.ENTITY, WebResearchTool.classify("海康威视 2026 财报"))
    }

    @Test
    fun fanoutTimeAppendsYearAndEnVariant() {
        val out = WebResearchTool.fanout("美联储 最新 利率", WebResearchTool.Intent.TIME, NOW)
        assertEquals(2, out.size)
        assertTrue(out[0].contains("2026"))
        assertTrue(out[1].startsWith("Fed rate decision 2026"))
    }

    @Test
    fun fanoutTimeWithoutTableHitNoEnglish() {
        val out = WebResearchTool.fanout("重庆 最新 火锅", WebResearchTool.Intent.TIME, NOW)
        assertEquals(1, out.size)
        assertTrue(out[0].contains("2026"))
    }

    @Test
    fun fanoutContrastSplitsTwoSides() {
        val out = WebResearchTool.fanout("KMP 和 Flutter 哪个好", WebResearchTool.Intent.CONTRAST, NOW)
        // KMP / Flutter / 原句 = 3（上限内）
        assertEquals(3, out.size)
        assertTrue(out.contains("KMP"))
        assertTrue(out.contains("Flutter"))
    }

    @Test
    fun fanoutEntitySingleQuery() {
        val out = WebResearchTool.fanout("海康威视 2026 财报", WebResearchTool.Intent.ENTITY, NOW)
        assertEquals(listOf("海康威视 2026 财报"), out)
    }

    /* ---------------- web_research：管道合并与失败标注 ---------------- */

    private class FakeSearch(private val results: Map<String, List<SearchHit>>) : WebSearchPort {
        val calls = mutableListOf<String>()
        override suspend fun search(query: String, limit: Int): List<SearchHit> {
            calls.add(query)
            return results[query] ?: throw WebLookupError(WebErrors.SEARCH_BLOCKED, "blocked")
        }
    }

    private class FakePage(private val bodies: Map<String, String>) : PageFetchPort {
        override suspend fun fetch(url: String) = FetchedPage(url, bodies[url])
    }

    private val NOW_MS = { NOW }

    @Test
    fun pipelineMergesAndCites() {
        val search = FakeSearch(
            mapOf(
                "美联储 最新 利率 2026" to listOf(
                    SearchHit("美联储维持利率不变的决定", "https://reuters.com/fed", "美联储在2026-12-10维持利率3.75%"),
                    SearchHit("市场对利率的反应", "https://xueqiu.com/post1", "利率决议后美股上涨"),
                ),
                "Fed rate decision 2026" to listOf(
                    SearchHit("美联储维持利率不变的决定（英文源）", "https://reuters.com/fed", "重复 URL 应去重"),
                    SearchHit("Fed 官方声明翻译", "https://federalreserve.gov/2026", "Fed 2026-12-10 声明"),
                ),
            ),
        )
        val lookup = WebLookupTool(search, FakePage(mapOf("https://reuters.com/fed" to "美联储 2026-12-10 维持利率不变。官方声明全文。")))
        val diag = mutableListOf<String>()
        val block = kotlinx.coroutines.runBlocking {
            WebResearchTool.runPipeline(lookup, "美联储 最新 利率", listOf("美联储 最新 利率 2026", "Fed rate decision 2026"), diag::add)
        }
        // 两条扇出 query 都被检索
        assertEquals(2, search.calls.size)
        // URL 去重后 3 个来源（正文/摘要标注 + 引用编号）
        assertTrue(block.contains("[正文 1]"), block)
        assertTrue(block.contains("https://federalreserve.gov/2026"))
        assertTrue(block.contains("reuters.com/fed"))
        assertTrue(!block.contains("重复 URL 应去重") || block.split("reuters.com/fed").size - 1 <= 1)
    }

    @Test
    fun pipelineNotesChallengeFailures() {
        val search = FakeSearch(
            mapOf(
                "q1" to listOf(
                    SearchHit("第一个来源标题足够长", "https://blocked-one.com/a", "摘要一"),
                    SearchHit("第二个来源标题足够长", "https://ok.com/b", "摘要二 2026-12-01"),
                ),
            ),
        )
        val lookup = WebLookupTool(search, FakePage(emptyMap()))
        val diag = mutableListOf<String>()
        val block = kotlinx.coroutines.runBlocking {
            WebResearchTool.runPipeline(lookup, "q1", listOf("q1"), diag::add)
        }
        // blocked-one.com 抓取失败（403 类），ok.com 用摘要兜底 → 失败数如实标注
        assertTrue(block.contains("来源拒绝访问"), block)
        assertTrue(block.contains("摘要"), block)
    }

    @Test
    fun pipelineAllSearchFailedThrowsEmpty() {
        val search = FakeSearch(emptyMap())
        val lookup = WebLookupTool(search, FakePage(emptyMap()))
        try {
            kotlinx.coroutines.runBlocking { WebResearchTool.runPipeline(lookup, "q", listOf("q"), {}) }
            kotlin.test.fail("expected WebLookupError")
        } catch (e: WebLookupError) {
            assertEquals(WebErrors.SEARCH_EMPTY, e.code)
        }
    }

    @Test
    fun toolSpecEndToEndReturnsBlockOrHumanMessage() {
        val search = FakeSearch(
            mapOf("美联储 最新 利率 2026" to listOf(SearchHit("美联储利率决议解读文章", "https://reuters.com/x", "2026-12-10 利率 3.75% 决议"))),
        )
        val spec = WebResearchTool.spec(search, FakePage(emptyMap()), diag = {}, now = NOW_MS)
        val out = kotlinx.coroutines.runBlocking {
            spec.handler(JObj().put("query", "美联储 最新 利率"))
        }
        assertTrue(out.contains("reuters.com/x"), out)
        // 空参数 → 人话
        val bad = kotlinx.coroutines.runBlocking { spec.handler(JObj().put("query", "？")) }
        assertTrue(bad.contains("调研主题"), bad)
    }
}
