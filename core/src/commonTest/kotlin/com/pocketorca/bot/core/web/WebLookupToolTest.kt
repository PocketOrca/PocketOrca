package com.pocketorca.bot.core.web

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// web_lookup 纯逻辑测试：假端口回放，不碰真网（SPEC §8 的前 6 条）。
class WebLookupToolTest {

    private class FakeSearch(private val hits: List<SearchHit>, private val fail: Boolean = false) : WebSearchPort {
        override suspend fun search(query: String, limit: Int): List<SearchHit> {
            if (fail) throw IllegalStateException("boom")
            return hits.take(limit)
        }
    }

    private class FakeFetch(private val pages: Map<String, String?>) : PageFetchPort {
        override suspend fun fetch(url: String) = FetchedPage(url, pages[url])
    }

    private fun hit(i: Int, title: String = "小米汽车销量分析 $i") = SearchHit(
        title = title,
        url = "https://example$i.com/post",
        snippet = "2026-11 小米汽车销量 $i 万辆",
    )

    @Test
    fun allFetchedPicksTopThreeWithinBudget() = runTest {
        val hits = (1..5).map { hit(it) }
        val body = "小米汽车销量正文 ".repeat(200)
        val tool = WebLookupTool(FakeSearch(hits), FakeFetch(hits.associate { it.url to body }))
        val r = tool.run("小米汽车销量")
        assertEquals(3, r.sources.size)
        assertEquals(0, r.failedFetches)
        assertTrue(r.sources.none { it.fromSnippet })
        assertTrue(r.answerBlock.length <= WebLimit.BLOCK_BUDGET)
        assertTrue(r.answerBlock.contains("https://example1.com/post"))
        assertTrue(r.answerBlock.contains("外部网页内容"))
    }

    @Test
    fun allFetchFailedFallsBackToSnippets() = runTest {
        val hits = (1..4).map { hit(it) }
        val tool = WebLookupTool(FakeSearch(hits), FakeFetch(emptyMap()))
        val r = tool.run("小米汽车销量")
        assertEquals(4, r.failedFetches)
        assertTrue(r.sources.isNotEmpty())
        assertTrue(r.sources.all { it.fromSnippet })
        assertTrue(r.answerBlock.startsWith("[搜索结果可能过时"))
        assertTrue(r.answerBlock.contains("[网页全部只拿到搜索摘要"))
    }

    @Test
    fun emptySearchThrowsSearchEmpty() = runTest {
        val tool = WebLookupTool(FakeSearch(emptyList()), FakeFetch(emptyMap()))
        val e = assertFailsWith<WebLookupError> { tool.run("小米汽车销量") }
        assertEquals(WebErrors.SEARCH_EMPTY, e.code)
    }

    @Test
    fun searchFailureThrowsUnavailable() = runTest {
        val tool = WebLookupTool(FakeSearch(emptyList(), fail = true), FakeFetch(emptyMap()))
        val e = assertFailsWith<WebLookupError> { tool.run("x") }
        assertEquals(WebErrors.SEARCH_UNAVAILABLE, e.code)
    }

    @Test
    fun blankQueryRejected() = runTest {
        val tool = WebLookupTool(FakeSearch(emptyList()), FakeFetch(emptyMap()))
        val e = assertFailsWith<WebLookupError> { tool.run("  ") }
        assertEquals(WebErrors.INVALID_ARGUMENT, e.code)
    }

    @Test
    fun privateUrlsAreNotFetched() = runTest {
        val hits = listOf(
            SearchHit("本地服务", "http://127.0.0.1:8081/admin", "x"),
            hit(2),
        )
        val fetched = mutableListOf<String>()
        val tool = WebLookupTool(FakeSearch(hits), object : PageFetchPort {
            override suspend fun fetch(url: String): FetchedPage {
                fetched += url
                return FetchedPage(url, "小米汽车销量正文".repeat(60))
            }
        })
        val r = tool.run("小米汽车销量")
        // vc36：SSRF 不允许的 URL 在抓取前就被剔除，既不抓也不当摘要候选。
        assertTrue(fetched.none { it.contains("127.0.0.1") })
        assertEquals(0, r.failedFetches)
        assertTrue(r.sources.none { it.url.contains("127.0.0.1") })
    }

    @Test
    fun channelPagesAreSkippedButKeptAsSnippet() = runTest {
        val hits = listOf(
            SearchHit("科技频道", "https://news.cctv.com/tech/", "央视科技频道，覆盖前沿科技动态"),
            SearchHit("澎湃科技", "https://www.thepaper.cn/channel_119908", "澎湃新闻科技频道"),
            hit(3),
        )
        val fetched = mutableListOf<String>()
        val tool = WebLookupTool(FakeSearch(hits), object : PageFetchPort {
            override suspend fun fetch(url: String): FetchedPage {
                fetched += url
                return FetchedPage(url, "小米汽车销量正文".repeat(100))
            }
        })
        val r = tool.run("小米汽车销量")
        // 频道页不烧抓取预算
        assertEquals(1, fetched.size)
        assertTrue(fetched[0].contains("example3.com"))
        // 但也不丢：正文条目优先占位，频道页只在正文不足时以摘要补位
        assertEquals(1, r.sources.count { !it.fromSnippet })
        assertEquals(0, r.failedFetches)
    }

    @Test
    fun bodyExcerptGets1800AndSnippetStays450() = runTest {
        val longBody = "小米汽车销量正文".repeat(600) // 4800 字
        val hits = listOf(hit(1), hit(2))
        val tool = WebLookupTool(FakeSearch(hits), FakeFetch(mapOf(hits[0].url to longBody)))
        val r = tool.run("小米汽车销量")
        val body = r.sources.first { !it.fromSnippet }
        assertEquals(WebLimit.EXCERPT_CHARS, body.excerpt.length)
        assertEquals(1_800, body.excerpt.length)
        val snippet = r.sources.first { it.fromSnippet }
        assertTrue(snippet.excerpt.length <= WebLimit.SNIPPET_CHARS)
        assertTrue(r.answerBlock.length <= WebLimit.BLOCK_BUDGET)
    }

    @Test
    fun channelLinksExtractOnlyArticleishSameHost() {
        val html = """
            <html><body>
            <a href="/newsDetail_forward_34689109">AI再次挑战百年数学难题，OpenAI连发12篇手稿</a>
            <a href="https://www.thepaper.cn/newsDetail_forward_34690016">对话密码学研究者王更：AI带来的冲击像海啸</a>
            <a href="https://evil.example.com/newsDetail_forward_1">外站链接不要</a>
            <a href="/about">短标题不取</a>
            <a href="/channel_119908">频道页自己不要：科技频道首页</a>
            <script><a href="/newsDetail_forward_99999999">脚本里的链接不要</a></script>
            </body></html>
        """.trimIndent()
        val links = ChannelLinks.extract(html, "https://www.thepaper.cn/channel_119908", 5)
        assertEquals(2, links.size)
        assertEquals("https://www.thepaper.cn/newsDetail_forward_34689109", links[0].url)
        assertTrue(links[1].url.startsWith("https://www.thepaper.cn/"))
    }

    @Test
    fun channelOnlySerpHopsOneLevelToArticle() = runTest {
        // vc36：SERP 全是频道页（真实的「科技新闻」形态）→ 下一跳抽链接 → 抓到正文
        val channel = SearchHit("科技频道", "https://www.stdaily.com/", "科技日报首页，覆盖前沿科技")
        val articleUrl = "https://www.stdaily.com/web/gdxw/2026-12/13/content_629018.html"
        val fetcher = object : PageFetchPort {
            override suspend fun fetch(url: String): FetchedPage =
                if (url == articleUrl) FetchedPage(url, "国家公祭日文章正文".repeat(100)) else FetchedPage(url, null)

            override suspend fun fetchHtml(url: String): String? = if (url == channel.url) {
                """<a href="$articleUrl">叩响和平钟，砥砺复兴路——写在第十三个国家公祭日到来之际</a>"""
            } else null
        }
        val r = WebLookupTool(FakeSearch(listOf(channel)), fetcher).run("国家公祭日 相关报道")
        assertEquals(1, r.sources.count { !it.fromSnippet })
        assertTrue(r.sources.any { it.url == articleUrl })
        assertTrue(r.answerBlock.contains("国家公祭日文章正文"))
    }

    @Test
    fun articleGateClassifiesRealSerpUrls() {
        // 1213 实测 SERP 里真实出现过的 URL
        assertTrue(!ArticleGate.isLikelyArticle("https://news.cctv.com/tech/"))
        assertTrue(!ArticleGate.isLikelyArticle("https://www.thepaper.cn/channel_119908"))
        assertTrue(!ArticleGate.isLikelyArticle("https://www.36kr.com/"))
        assertTrue(!ArticleGate.isLikelyArticle("https://www.stdaily.com/"))
        assertTrue(!ArticleGate.isLikelyArticle("https://www.hikvision.com/cn/"))
        assertTrue(ArticleGate.isLikelyArticle("https://www.toutiao.com/article/7656640211637879330/"))
        assertTrue(ArticleGate.isLikelyArticle("https://zhuanlan.zhihu.com/p/641584663"))
        assertTrue(ArticleGate.isLikelyArticle("https://www.sohu.com/a/931523259_122495397"))
        assertTrue(ArticleGate.isLikelyArticle("https://mobile.zol.com.cn/1053/10537049_all.html"))
        // 未知形态一律当文章（宁白抓一次，不误杀）
        assertTrue(ArticleGate.isLikelyArticle("https://example.com/post"))
    }

    @Test
    fun junkRawMarkdownIsDroppedByScore() {
        val q = "kotlin multiplatform"
        val junk = SearchHit(
            title = "[//]: # (title: 常见问题解答)",
            url = "https://github.com/a/b/raw/main/docs/faq.md",
            snippet = "",
        )
        val (s, _) = WebScorer.score(q, junk, "x".repeat(2000), 0L)
        assertTrue(s < WebLimit.MIN_SCORE, "score=$s")
    }

    @Test
    fun extractorDropsBoilerplateAndKeepsTableRows() {
        val html = """
            <html><head><title>销量页</title></head><body>
            <nav>首页 车型 经销商</nav>
            <p>小米汽车2026年11月销量51254辆，创历史新高，位列新势力第二。</p>
            <table><tr><td>小米汽车</td><td>51254</td><td>50123</td></tr></table>
            <p>粤B2-20040647号-133 增值电信业务经营许可证</p>
            <script>var x=1;</script>
            </body></html>
        """.trimIndent()
        val text = WebPageExtractor.extract(html)
        assertTrue(text.contains("小米汽车2026年11月销量51254辆"))
        assertTrue(text.contains("小米汽车 | 51254 | 50123"))
        assertTrue(!text.contains("粤B2-20040647"))
        assertTrue(!text.contains("var x=1"))
        assertEquals("销量页", WebPageExtractor.title(html))
    }

    @Test
    fun scorerTermsSplitLatinAndCjkBigrams() {
        val (latin, grams) = WebScorer.terms("Kotlin 多平台开发 kmp")
        assertTrue("kotlin" in latin && "kmp" in latin)
        assertTrue("多平" in grams && "平台" in grams)
    }

    @Test
    fun urlGuardBlocksPrivateRanges() {
        assertTrue(UrlGuard.isAllowed("https://example.com/a"))
        assertTrue(!UrlGuard.isAllowed("http://127.0.0.1/x"))
        assertTrue(!UrlGuard.isAllowed("http://192.168.1.223:8080/search"))
        assertTrue(!UrlGuard.isAllowed("http://169.254.1.1/"))
        assertTrue(!UrlGuard.isAllowed("http://localhost:8081/"))
        assertTrue(!UrlGuard.isAllowed("file:///etc/passwd"))
    }
}
