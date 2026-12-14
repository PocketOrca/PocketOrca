package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.HtmlText
import com.pocketorca.bot.core.web.WebSearchTool
import com.pocketorca.bot.core.web.WebErrors
import com.pocketorca.bot.core.web.WebLookupError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * BingEngine 离线测试：真实页面 fixture（1213 抓取，火锅 113KB / 海康 112KB）+ 合成异常页。
 * 不碰网；fixture 在 `core/src/jvmTest/resources/web/`。
 */
class BingEngineTest {

    private fun fixture(name: String): String =
        BingEngineTest::class.java.getResource("/web/$name")!!.readText()

    @Test
    fun parseHotpotReturnsCleanHits() {
        val hits = BingEngine.parse(fixture("hotpot.html"), 10)
        assertTrue(hits.size >= 5, "hotpot hits=${hits.size}")
        assertEquals(hits.size, hits.map { it.url }.distinct().size, "URL 必须去重")
        for (h in hits) {
            assertTrue(h.title.length >= 4, "标题太短: ${h.title}")
            assertTrue(h.url.startsWith("http"), "URL 非法: ${h.url}")
            assertFalse(h.url.contains("bing.com/ck/"), "跳转链混入: ${h.url}")
        }
        assertTrue(hits.count { it.snippet.isNotBlank() } >= hits.size / 2, "摘要覆盖过低")
    }

    @Test
    fun parseHaikangWorks() {
        val hits = BingEngine.parse(fixture("haikang.html"), 10)
        assertTrue(hits.size >= 5, "haikang hits=${hits.size}")
        assertTrue(hits.any { it.title.contains("海康") })
    }

    @Test
    fun buildUrlEncodesQueryAndParams() {
        val url = BingEngine.buildUrl("重庆 火锅")
        assertTrue(url.startsWith("https://cn.bing.com/search?q="))
        assertTrue(url.contains("%E9%87%8D%E5%BA%86"))
        assertTrue(url.contains("setlang=zh-CN"))
        // W1：非时效型不带 qft；时效型带 interval"7"（1214 实测时效主参数）
        assertTrue(!url.contains("qft"))
        val ts = BingEngine.buildUrl("美联储 最新 利率", timeSensitive = true)
        assertTrue(ts.endsWith(BingEngine.QFT_RECENT), ts)
        val auto = BingEngine.buildUrl("美联储 最新 利率", WebSearchTool.isTimeSensitive("美联储 最新 利率"))
        assertTrue(auto.endsWith(BingEngine.QFT_RECENT), auto)
    }

    @Test
    fun captchaPageIsBlockedNotEmpty() {
        val e = assertFailsWith<WebLookupError> { BingEngine.classifyEmpty(fixture("captcha.html")) }
        assertEquals(WebErrors.SEARCH_BLOCKED, e.code)
    }

    @Test
    fun domChangeIsParseFailedNotEmpty() {
        val broken = fixture("hotpot.html").replace("b_algo", "b_xxx")
        assertEquals(0, BingEngine.parse(broken, 10).size)
        val e = assertFailsWith<WebLookupError> { BingEngine.classifyEmpty(broken) }
        assertEquals(WebErrors.SEARCH_PARSE_FAILED, e.code)
    }

    @Test
    fun adAndRedirectBlocksAreFiltered() {
        val html = """
            <li class="b_algo"><h2><a href="https://good.example/a">正常结果标题</a></h2>
              <p class="b_lineclamp2">这是正常摘要，长度足够用于测试过滤逻辑。</p></li>
            <li class="b_algo b_ad"><h2><a href="https://ad.example/x">广告结果标题</a></h2><p>广告</p></li>
            <li class="b_algo"><h2><a href="https://www.bing.com/ck/a?u=a1https">跳转链结果</a></h2><p>摘要</p></li>
        """.trimIndent()
        val hits = BingEngine.parse(html, 10)
        assertEquals(1, hits.size)
        assertEquals("https://good.example/a", hits[0].url)
    }

    @Test
    fun htmlEntitiesDecoded() {
        // &#0183; 是十进制 183 → '·'（中间点），不是八进制、不是字符串 "183"。
        assertEquals("·", HtmlText.decode("&#0183;"))
        assertEquals("手机 ·元 & 配件", HtmlText.clean("手机&ensp;&#0183;元 &amp; 配件"))
        assertEquals("a b", HtmlText.clean("<b>a</b>&nbsp;b"))
        assertTrue(HtmlText.urlEncode("火锅").startsWith("%E7%81%AB"))
    }
}
