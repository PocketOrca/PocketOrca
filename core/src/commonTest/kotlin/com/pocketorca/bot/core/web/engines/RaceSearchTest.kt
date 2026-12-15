package com.pocketorca.bot.core.web.engines

import com.pocketorca.bot.core.web.SearchHit
import com.pocketorca.bot.core.web.WebLookupError
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * vc54 RaceSearch 单测：TIME 查询双发竞速——先返回且过相关性校验者赢、慢者被取消、
 * 垃圾不当选（200 带垃圾=失败，另一路补位）、两路全败抛最后错误。
 */
class RaceSearchTest {

    private val diag = mutableListOf<String>()

    @Test
    fun `fast garbage loses to slow valid engine`() = runBlocking {
        val fast = object : com.pocketorca.bot.core.web.WebSearchPort {
            override suspend fun search(query: String, limit: Int): List<SearchHit> {
                delay(10)
                return listOf(SearchHit("白酒广告大全", "https://junk.example.com/1", "好酒"))
            }
        }
        val slow = object : com.pocketorca.bot.core.web.WebSearchPort {
            override suspend fun search(query: String, limit: Int): List<SearchHit> {
                delay(80)
                return listOf(SearchHit("美联储最新利率决议相关报道", "https://news.example.com/2", "加息"))
            }
        }
        val hits = RaceSearch(fast, slow, diag = { diag.add(it) }).search("美联储 利率", 6)
        assertTrue(hits.single().url.contains("news.example.com"), "快但垃圾的一路不得当选")
        assertTrue(diag.any { it.contains("win=sogou") })
    }

    @Test
    fun `first valid wins and loser is cancelled`() = runBlocking {
        var slowCalled = false
        val slow = object : com.pocketorca.bot.core.web.WebSearchPort {
            override suspend fun search(query: String, limit: Int): List<SearchHit> {
                slowCalled = true
                delay(5_000)
                return listOf(SearchHit("慢路结果标题", "https://slow.example.com/1", "x"))
            }
        }
        val fast = object : com.pocketorca.bot.core.web.WebSearchPort {
            override suspend fun search(query: String, limit: Int) =
                listOf(SearchHit("美联储最新利率决议相关报道", "https://fast.example.com/1", "x"))
        }
        val t0 = kotlinx.datetime.Clock.System.now().toEpochMilliseconds()
        val hits = RaceSearch(slow, fast).search("美联储 利率", 6)
        val elapsed = kotlinx.datetime.Clock.System.now().toEpochMilliseconds() - t0
        assertTrue(hits.single().url.contains("fast.example.com"))
        assertTrue(elapsed < 2_000, "慢路被取消不阻塞返回，实测 ${elapsed}ms")
        // cancel 协作式：慢路若已进入 delay 会被取消；用标志确认它确实被启动过（竞速确实双发）
        assertTrue(slowCalled)
    }

    @Test
    fun `both invalid throws last error`() = runBlocking {
        val junk = object : com.pocketorca.bot.core.web.WebSearchPort {
            override suspend fun search(query: String, limit: Int) =
                listOf(SearchHit("无关广告", "https://j.example.com/1", "x"))
        }
        val err = object : com.pocketorca.bot.core.web.WebSearchPort {
            override suspend fun search(query: String, limit: Int): List<SearchHit> =
                throw WebLookupError("SEARCH_BLOCKED", "被限")
        }
        val e = runCatching { RaceSearch(junk, err).search("美联储 利率", 6) }.exceptionOrNull()
        assertTrue(e is WebLookupError, "两路全败必须抛可解释错误，实际 $e")
        assertEquals("SEARCH_BLOCKED", (e as WebLookupError).code, "抛最后一个完成的错误")
    }
}
