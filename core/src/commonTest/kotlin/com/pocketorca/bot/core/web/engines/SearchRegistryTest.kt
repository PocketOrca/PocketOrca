package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebErrors
import com.pocketorca.bot.core.web.WebLookupError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * W2 验收（WEB-RESEARCH 任务书 §5）：四层注册表 failover 顺序、空结果推进、
 * 无配置跳过 L4、全败报 SEARCH_UNAVAILABLE、L4 配置后参与。
 */
class SearchRegistryTest {

    private class Ok(private val tag: String) : com.pocketorca.bot.core.web.WebSearchPort {
        // vc51：相关性硬校验要求结果与查询相关，fixture 把 query 原样编进标题保证相关
        override suspend fun search(query: String, limit: Int) =
            listOf(SearchHit("$tag $query 标题足够长了", "https://$tag.example.com/x", "摘要"))
    }

    private class Err(private val code: String) : com.pocketorca.bot.core.web.WebSearchPort {
        override suspend fun search(query: String, limit: Int): List<SearchHit> =
            throw WebLookupError(code, "err")
    }

    private class Empty : com.pocketorca.bot.core.web.WebSearchPort {
        override suspend fun search(query: String, limit: Int) = emptyList<SearchHit>()
    }

    private class Recording(
        val calls: MutableList<String>,
        private val tag: String,
        private val behavior: suspend (String) -> List<SearchHit>,
    ) : com.pocketorca.bot.core.web.WebSearchPort {
        override suspend fun search(query: String, limit: Int): List<SearchHit> {
            calls.add(tag)
            return behavior(query)
        }
    }

    @Test
    fun failoverInLayerOrder() {
        val calls = mutableListOf<String>()
        val registry = SearchRegistry(
            listOf(
                SearchRegistry.Layer("bing", Recording(calls, "bing") { throw WebLookupError(WebErrors.SEARCH_BLOCKED, "x") }),
                SearchRegistry.Layer("baidu", Recording(calls, "baidu") { throw WebLookupError(WebErrors.SEARCH_PARSE_FAILED, "x") }),
                SearchRegistry.Layer("ddg", Recording(calls, "ddg") { throw WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "x") }),
                SearchRegistry.Layer("custom", Recording(calls, "custom") { Ok("custom").search(it, 6) }),
            ),
        )
        val hits = kotlinx.coroutines.runBlocking { registry.search("美联储 最新 利率", 6) }
        assertEquals(listOf("bing", "baidu", "ddg", "custom"), calls)
        assertTrue(hits.single().url.contains("custom"))
    }

    @Test
    fun emptyResultMovesToNextLayer() {
        val registry = SearchRegistry(
            listOf(
                SearchRegistry.Layer("bing", Empty()),
                SearchRegistry.Layer("baidu", Ok("baidu")),
            ),
        )
        val hits = kotlinx.coroutines.runBlocking { registry.search("q", 6) }
        assertTrue(hits.single().url.contains("baidu"))
    }

    @Test
    fun nullLayerIsSkipped() {
        val calls = mutableListOf<String>()
        val registry = SearchRegistry(
            listOf(
                SearchRegistry.Layer("bing", Recording(calls, "bing") { throw WebLookupError(WebErrors.SEARCH_BLOCKED, "x") }),
                SearchRegistry.Layer("custom", null),
                SearchRegistry.Layer("ddg", Recording(calls, "ddg") { Ok("ddg").search(it, 6) }),
            ),
        )
        val hits = kotlinx.coroutines.runBlocking { registry.search("q", 6) }
        assertEquals(listOf("bing", "ddg"), calls)
        assertTrue(hits.single().url.contains("ddg"))
    }

    @Test
    fun allFailThrowsLastError() {
        val registry = SearchRegistry(
            listOf(
                SearchRegistry.Layer("bing", Err(WebErrors.SEARCH_BLOCKED)),
                SearchRegistry.Layer("baidu", Err(WebErrors.SEARCH_UNAVAILABLE)),
            ),
        )
        val e = assertFailsWith<WebLookupError> {
            kotlinx.coroutines.runBlocking { registry.search("q", 6) }
        }
        assertEquals(WebErrors.SEARCH_UNAVAILABLE, e.code)
    }

    @Test
    fun allEmptyThrowsSearchEmpty() {
        val registry = SearchRegistry(listOf(SearchRegistry.Layer("bing", Empty())))
        val e = assertFailsWith<WebLookupError> {
            kotlinx.coroutines.runBlocking { registry.search("q", 6) }
        }
        assertEquals(WebErrors.SEARCH_EMPTY, e.code)
    }

    @Test
    fun noLayersThrowsUnavailable() {
        val registry = SearchRegistry(listOf(SearchRegistry.Layer("custom", null)))
        val e = assertFailsWith<WebLookupError> {
            kotlinx.coroutines.runBlocking { registry.search("q", 6) }
        }
        assertEquals(WebErrors.SEARCH_UNAVAILABLE, e.code)
    }
}
