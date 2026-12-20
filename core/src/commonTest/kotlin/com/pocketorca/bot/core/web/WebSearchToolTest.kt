package com.pocketorca.bot.core.web

import com.pocketorca.bot.core.agent.ToolPort
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.tools.ToolRegistry
import com.pocketorca.bot.core.tools.ToolSpec
import com.pocketorca.bot.core.tools.schema
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** web_search 工具层：query 归一、错误文案、注册表运行时开关（E-2/E-4/E-5）。 */
class WebSearchToolTest {

    @Test
    fun normalizeStripsQuestionWordsAndPunctuation() {
        assertEquals("重庆火锅", WebSearchTool.normalize("重庆火锅怎么样？"))
        assertEquals("手机端跑大模型量化 方案", WebSearchTool.normalize("帮我看看手机端跑大模型量化有什么方案"))
        assertEquals("海康威视 2026 财报", WebSearchTool.normalize("请问海康威视 2026 财报？"))
        assertEquals("MLC-LLM 安卓 部署", WebSearchTool.normalize("MLC-LLM 安卓 部署"))
    }

    @Test
    fun normalizeTruncatesAndRejectsPunctuationOnly() {
        val long = "啊".repeat(300)
        assertEquals(WebLimit.MAX_QUERY_CHARS, WebSearchTool.normalize(long).length)
        assertEquals("", WebSearchTool.normalize("？？？。"))
        assertEquals("", WebSearchTool.normalize("   "))
    }

    @Test
    fun userMessagesCoverAllCodesAndSayDoNotFabricate() {
        val codes = listOf(
            WebErrors.SEARCH_BLOCKED, WebErrors.SEARCH_PARSE_FAILED, WebErrors.SEARCH_EMPTY,
            WebErrors.SEARCH_UNAVAILABLE, WebErrors.FETCH_ALL_FAILED, WebErrors.INVALID_ARGUMENT,
            WebErrors.TIMEOUT,
        )
        for (c in codes) {
            val m = WebSearchTool.userMessage(c)
            assertTrue(m.isNotBlank(), "code $c 无文案")
            assertFalse(m.contains("null"))
        }
        assertTrue(WebSearchTool.userMessage(WebErrors.SEARCH_EMPTY).contains("不要编造"))
    }

    @Test
    fun blockedDomainIsRejected() {
        assertTrue(WebSafety.isBlocked("https://www.pornhub.com/view"))
        assertTrue(WebSafety.isBlocked("https://m.bet365.com/x"))
        assertFalse(WebSafety.isBlocked("https://www.sohu.com/a/1"))
        assertFalse(WebSafety.isBlocked("https://example.com"))
    }

    @Test
    fun registryHidesAndRejectsDisabledTool() = runTest {
        val spec = ToolSpec(
            name = WebSearchTool.NAME,
            description = "d",
            parameters = schema(emptyMap(), emptyList()),
        ) { "ok" }
        val reg = ToolRegistry(listOf(spec))
        assertTrue(reg.isEnabled(WebSearchTool.NAME))
        assertTrue(reg.toolsJson().toString().contains(WebSearchTool.NAME))

        reg.setDisabled(WebSearchTool.NAME, true)
        assertFalse(reg.isEnabled(WebSearchTool.NAME))
        assertFalse(reg.toolsJson().toString().contains(WebSearchTool.NAME))
        val out = reg.call(WebSearchTool.NAME, JObj().toString())
        assertTrue(out.contains("没有名为"))

        reg.setDisabled(WebSearchTool.NAME, false)
        assertTrue(reg.isEnabled(WebSearchTool.NAME))
        assertEquals("ok", reg.call(WebSearchTool.NAME, "{}"))
    }

    /** vc67：联网短路轮次按请求摘掉 web 工具，且不改全局状态（其它轮次照常可见）。 */
    @Test
    fun excludingRemovesToolsOnlyForThatRequest() = runTest {
        val web = ToolSpec(
            name = WebSearchTool.NAME,
            description = "d",
            parameters = schema(emptyMap(), emptyList()),
        ) { "ok" }
        val now = ToolSpec(
            name = "now",
            description = "d",
            parameters = schema(emptyMap(), emptyList()),
        ) { "ok" }
        val reg = ToolRegistry(listOf(web, now))
        val filtered = reg.toolsJson(excluding = setOf(WebSearchTool.NAME)).toString()
        assertFalse(filtered.contains(WebSearchTool.NAME))
        assertTrue(filtered.contains("\"now\""))
        // 全局 disabled 未被触碰：默认 toolsJson 仍含 web_search
        assertTrue(reg.toolsJson().toString().contains(WebSearchTool.NAME))
        assertTrue(reg.isEnabled(WebSearchTool.NAME))
    }
}
