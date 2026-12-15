package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebErrors
import com.pocketorca.bot.core.web.WebLookupError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * vc53 熔断回归：质量失败统一计数（空/无关/异常）→ 连续 2 次冷却跳过 →
 * 冷却过期放行探测 → 成功清零。时钟注入，离线确定性。
 */
class SearchRegistryHealthTest {

    private class Ok(private val tag: String) : com.pocketorca.bot.core.web.WebSearchPort {
        override suspend fun search(query: String, limit: Int) =
            listOf(SearchHit("$tag $query 相关标题够长", "https://$tag.example.com/x", "摘要"))
    }

    private class AlwaysFail(private val code: String) : com.pocketorca.bot.core.web.WebSearchPort {
        var calls = 0
        override suspend fun search(query: String, limit: Int): List<SearchHit> {
            calls++
            throw WebLookupError(code, "err")
        }
    }

    @Test
    fun `two consecutive failures trip breaker and skip layer`() = kotlinx.coroutines.runBlocking {
        var now = 1_000L
        val bad = AlwaysFail(WebErrors.SEARCH_UNAVAILABLE)
        val good = Ok("ddg")
        val reg = SearchRegistry(
            listOf(SearchRegistry.Layer("bad", bad), SearchRegistry.Layer("ddg", good)),
            nowMs = { now },
        )
        reg.search("美联储利率", 6)
        reg.search("美联储利率", 6)
        assertEquals(2, bad.calls) // 两次都尝试了坏层
        reg.search("美联储利率", 6)
        assertEquals(2, bad.calls) // 第 3 次起熔断跳过，不再打坏层
        assertTrue(good.search("x", 1).isNotEmpty()) // good 一直兜底（自证可用）
    }

    @Test
    fun `success resets counter`() = kotlinx.coroutines.runBlocking {
        var now = 1_000L
        // 同一层「失败→成功→失败→成功」交替：若失败计数不清零，第 3 次调用会被熔断跳过
        var fail = false
        val toggling = object : com.pocketorca.bot.core.web.WebSearchPort {
            var calls = 0
            override suspend fun search(query: String, limit: Int): List<SearchHit> {
                calls++
                fail = !fail
                if (fail) throw WebLookupError(WebErrors.SEARCH_UNAVAILABLE, "e")
                return listOf(SearchHit("ok $query 相关标题够长", "https://ok.example.com", "s"))
            }
        }
        val reg = SearchRegistry(
            listOf(SearchRegistry.Layer("t", toggling), SearchRegistry.Layer("fb", Ok("fb"))),
            nowMs = { now },
        )
        reg.search("美联储利率", 6) // 失败（fb 兜底）
        reg.search("美联储利率", 6) // 成功（计数清零）
        reg.search("美联储利率", 6) // 再失败——若上一次成功没清零，这里会被跳过
        reg.search("美联储利率", 6) // 再成功
        assertEquals(4, toggling.calls)
    }

    @Test
    fun `cooldown expiry allows probe`() = kotlinx.coroutines.runBlocking {
        var now = 1_000L
        val bad = AlwaysFail(WebErrors.SEARCH_UNAVAILABLE)
        val good = Ok("ddg")
        val reg = SearchRegistry(
            listOf(SearchRegistry.Layer("bad", bad), SearchRegistry.Layer("ddg", good)),
            nowMs = { now },
        )
        reg.search("美联储利率", 6)
        reg.search("美联储利率", 6)
        now += SearchRegistry.COOLDOWN_MS + 1
        reg.search("美联储利率", 6)
        assertEquals(3, bad.calls) // 冷却过期放行一次探测
    }

    @Test
    fun `quality failure counts same as exception`() = kotlinx.coroutines.runBlocking {
        var now = 1_000L
        // 相关性不过（返回垃圾）也计入熔断——vc50 教训：200 带垃圾与 HTTP 异常同等对待
        val junk = object : com.pocketorca.bot.core.web.WebSearchPort {
            var calls = 0
            override suspend fun search(query: String, limit: Int): List<SearchHit> {
                calls++
                return listOf(SearchHit("白酒广告大全", "https://junk.example.com/1", "好酒"))
            }
        }
        val reg = SearchRegistry(
            listOf(SearchRegistry.Layer("junk", junk), SearchRegistry.Layer("ddg", Ok("ddg"))),
            nowMs = { now },
        )
        reg.search("美联储利率", 6)
        reg.search("美联储利率", 6)
        assertEquals(2, junk.calls)
        reg.search("美联储利率", 6)
        assertEquals(2, junk.calls) // 第 3 次被熔断跳过
    }
}
