package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.agent.newKtorClient
import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.port.MapFlagStore
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P0-3（1214 FIXPLAN §3）：抽取同批同 (ent,pred) 自相残杀的钉子。
 * 同批两条同键不同值：active 只留后出现的，前者降级进 proposals（Stats.proposal 计 1），不许静默丢。
 */
class ExtractBatchConflictTest {

    private val NOW = 1797132769145L
    private val tmp: File = createTempDir()
    private var server: HttpServer? = null

    private fun newStore(): MemoStore = MemoStore(
        FileMemoFiles(tmp),
        MapFlagStore(mapOf("memoExtract" to true)),
        createJvmDb(),
    ) { NOW }

    private fun startServer(body: String): String {
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/v1/chat/completions") { ex: HttpExchange ->
            val bytes = body.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        srv.start()
        server = srv
        return "http://127.0.0.1:" + srv.address.port + "/v1"
    }

    private fun chatBody(content: String): String =
        """{"choices":[{"message":{"role":"assistant","content":${esc(content)}}}]}"""

    private fun esc(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    @AfterTest
    fun cleanup() {
        server?.stop(0)
        tmp.deleteRecursively()
    }

    @Test
    fun sameKeyBatchLaterRowWinsEarlierDemotedToProposal() = runBlocking {
        val store = newStore()
        // 同批两条同 (ent,pred) 不同值，都是高置信直写档
        val base = startServer(
            chatBody(
                "[{\"ent\":\"我\",\"pred\":\"车\",\"val\":\"白色途观\",\"cat\":\"事实\",\"conf\":0.9}," +
                    "{\"ent\":\"我\",\"pred\":\"车\",\"val\":\"黑色途观\",\"cat\":\"事实\",\"conf\":0.9}]",
            ),
        )
        val ex = FactExtractor(store, newKtorClient(), baseUrl = { base }, bearer = { null }, now = { NOW })
        val st = ex.run("我的车是黑色途观，之前是白色的", "好")
        assertTrue(st.ok, st.summary())
        assertEquals(2, st.rows, st.summary())
        // 后者直写，前者降级进提案
        assertEquals(1, st.insert, st.summary())
        assertEquals(1, st.proposal, st.summary())
        val actives = store.facts().activeRows()
        assertEquals(1, actives.size, "同键只允许一条 active")
        assertEquals("黑色途观", actives.single().value, "后出现的优先")
        assertTrue(store.read("proposals").contains("白色途观"), "被淘汰的必须进提案，不许静默丢：" + store.read("proposals"))
    }

    @Test
    fun singleRowBatchBehaviorUnchanged() = runBlocking {
        val store = newStore()
        val base = startServer(
            chatBody("[{\"ent\":\"我\",\"pred\":\"车\",\"val\":\"黑色途观\",\"cat\":\"事实\",\"conf\":0.9}]"),
        )
        val ex = FactExtractor(store, newKtorClient(), baseUrl = { base }, bearer = { null }, now = { NOW })
        val st = ex.run("我的车是黑色途观", "好")
        assertTrue(st.ok, st.summary())
        assertEquals(1, st.insert)
        assertEquals(0, st.proposal)
        assertEquals(1, store.facts().activeRows().size)
    }
}
