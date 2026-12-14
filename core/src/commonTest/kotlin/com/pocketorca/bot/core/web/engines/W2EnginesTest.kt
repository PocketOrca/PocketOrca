package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebScorer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * W2 验收（任务书 §5-③）：BaiduEngine mu 字段解析 + DDGEngine uddg 解码 + WebScorer 自家域降权。
 * fixture 为 1214 实测页面结构的合成形态（mu JSON 字段 / uddg 跳转链）。
 */
class W2EnginesTest {

    private val NOW = 1_797_220_800_000L

    /* ---------------- BaiduEngine ---------------- */

    private val baiduFixture = """
        <html><head><script>
        window.data = [
        {"title":"美联储12月议息会议纪要解读","mu":"https:\/\/www.reuters.com\/fed\/2026-12-10","desc":"美联储宣布维持利率"},
        {"title":"ikan问答：美联储最新利率是多少","mu":"https:\/\/ikan.baidu.com\/question\/123","desc":"ikan 自家内容"},
        {"title":"雪球：利率决议后的市场","mu":"https:\/\/xueqiu.com\/post\/456","desc":"市场解读"}
        ];</script></head><body>百度安全验证占位不出现</body></html>
    """.trimIndent()

    @Test
    fun baiduParsesMuFieldWithUnescape() {
        val hits = BaiduEngine.parse(baiduFixture, 6)
        assertEquals(3, hits.size)
        assertEquals("https://www.reuters.com/fed/2026-12-10", hits[0].url)
        assertEquals("美联储12月议息会议纪要解读", hits[0].title)
        assertEquals("美联储宣布维持利率", hits[0].snippet)
    }

    @Test
    fun baiduEmptyWithoutMuThrowsParseFailed() {
        val e = assertFailsWith<com.pocketorca.bot.core.web.WebLookupError> {
            BaiduEngine.classifyEmpty("<html>正常页面但没有 mu 字段</html>")
        }
        assertEquals(com.pocketorca.bot.core.web.WebErrors.SEARCH_PARSE_FAILED, e.code)
    }

    @Test
    fun baiduCaptchaPageClassifiedBlocked() {
        val e = assertFailsWith<com.pocketorca.bot.core.web.WebLookupError> {
            BaiduEngine.classifyEmpty("<html>百度安全验证 wappass.baidu.com</html>")
        }
        assertEquals(com.pocketorca.bot.core.web.WebErrors.SEARCH_BLOCKED, e.code)
    }

    @Test
    fun baiduSelfDomainDemotedByScorer() {
        val ikan = SearchHit("ikan问答：美联储最新利率是多少", "https://ikan.baidu.com/question/123", "美联储宣布维持利率 2026-12-10")
        val reuters = SearchHit("美联储12月议息会议纪要解读", "https://www.reuters.com/fed/2026-12-10", "美联储宣布维持利率 2026-12-10")
        val di = WebScorer.score("美联储 最新 利率", ikan, null as String?, NOW)
        val dr = WebScorer.score("美联储 最新 利率", reuters, null as String?, NOW)
        // 自家域被 JUNK_SELF_HOST 惩罚
        assertEquals(WebScorer.JUNK_SELF_HOST, di.second.junk - dr.second.junk, 1e-9)
        assertTrue(dr.first > di.first)
    }

    /* ---------------- DdgEngine ---------------- */

    private val ddgFixture = """
        <html><body>
        <a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fwww.federalreserve.gov%2Freleases%2Fh15%2F&amp;rut=abc">H.15 Selected Interest Rates</a>
        <a class="result__snippet" href="#">Latest release: December 10, 2026 rates.</a>
        <a rel="nofollow" class="result__a" href="https://direct.example.com/page">直接外链不走跳转</a>
        <a class="result__snippet" href="#">second snippet</a>
        </body></html>
    """.trimIndent()

    @Test
    fun ddgDecodesUddgRedirectLinks() {
        val hits = DdgEngine.parse(ddgFixture, 6)
        assertEquals(2, hits.size)
        assertEquals("https://www.federalreserve.gov/releases/h15/", hits[0].url)
        assertEquals("H.15 Selected Interest Rates", hits[0].title)
        assertEquals("Latest release: December 10, 2026 rates.", hits[0].snippet)
        assertEquals("https://direct.example.com/page", hits[1].url)
    }

    @Test
    fun ddgRealUrlRejectsGarbage() {
        assertEquals(null, DdgEngine.realUrl("//duckduckgo.com/l/?rut=abc"))
        assertEquals(null, DdgEngine.realUrl("//duckduckgo.com/l/?uddg=not-a-url"))
        assertEquals(null, DdgEngine.realUrl("ftp://x.com/a"))
    }

    /* ---------------- GenericEndpointEngine ---------------- */

    @Test
    fun endpointValidateFormat() {
        GenericEndpointEngine.validate("https://api.bochaai.com/v1/web-search")
        GenericEndpointEngine.validate("http://192.168.1.5:8080/search")
        assertFailsWith<com.pocketorca.bot.core.web.WebLookupError> { GenericEndpointEngine.validate("api.bochaai.com/v1") }
        assertFailsWith<com.pocketorca.bot.core.web.WebLookupError> { GenericEndpointEngine.validate("https://a.com/ x") }
        assertFailsWith<com.pocketorca.bot.core.web.WebLookupError> { GenericEndpointEngine.validate("") }
    }

    @Test
    fun endpointParsesSearxngShape() {
        val body = """
            {"results":[
              {"url":"https://a.com/1","title":"第一条标题够长","content":"内容A"},
              {"url":"https://a.com/2","title":"第二条标题够长","snippet":"内容B"}
            ]}
        """.trimIndent()
        val hits = GenericEndpointEngine.parseResponse(body, 6)
        assertEquals(2, hits.size)
        assertEquals("https://a.com/1", hits[0].url)
        assertEquals("内容A", hits[0].snippet)
        assertEquals("内容B", hits[1].snippet)
    }

    @Test
    fun endpointParsesBochaShape() {
        val body = """
            {"code":200,"data":{"webPages":{"value":[
              {"name":"博查第一条结果标题够长","url":"https://b.com/1","snippet":"摘要1"},
              {"name":"博查第二条结果标题","url":"https://b.com/2","snippet":"摘要2"}
            ]}}}
        """.trimIndent()
        val hits = GenericEndpointEngine.parseResponse(body, 6)
        assertEquals(2, hits.size)
        assertEquals("https://b.com/1", hits[0].url)
        assertEquals("博查第一条结果标题够长", hits[0].title)
    }

    @Test
    fun endpointParsesGenericDataArrayShape() {
        val body = """
            {"data":[
              {"title":"通用第一条结果标题","url":"https://c.com/1","description":"描述1"}
            ]}
        """.trimIndent()
        val hits = GenericEndpointEngine.parseResponse(body, 6)
        assertEquals(1, hits.size)
        assertEquals("描述1", hits[0].snippet)
    }

    @Test
    fun endpointUnrecognisedBodyYieldsEmpty() {
        assertEquals(0, GenericEndpointEngine.parseResponse("<html>not json</html>", 6).size)
        assertEquals(0, GenericEndpointEngine.parseResponse("{\"foo\":1}", 6).size)
    }
}
