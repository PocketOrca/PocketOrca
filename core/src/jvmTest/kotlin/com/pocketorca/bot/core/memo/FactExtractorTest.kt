package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.port.MapFlagStore
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * FactExtractor：对话后抽取编排（旧 MainActivity.runExtract 等价行为）。
 *
 * 不手写期望值：直接断言链路结果——真 SQLite + 真文件层 + 假服务端返回模型抽取 JSON，
 * 看 facts 表 / proposals 文件 / Stats 计数是否与旧实现同口径。
 */
class FactExtractorTest {

    private val NOW = 1797132769145L // 2026-12-13 前后，与 golden 用例同时区基准
    private val tmp: File = createTempDir()
    private var server: HttpServer? = null

    private fun newStore(extract: Boolean = true): MemoStore = MemoStore(
        FileMemoFiles(tmp),
        MapFlagStore(mapOf("memoExtract" to extract)),
        createJvmDb(),
    ) { NOW }

    private fun newExtractor(store: MemoStore, base: String): FactExtractor {
        val client = com.pocketorca.bot.core.agent.newKtorClient()
        return FactExtractor(store, client, baseUrl = { base }, bearer = { null }, now = { NOW })
    }

    private fun startServer(status: Int, body: String, delayMs: Long = 0): String {
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/v1/chat/completions") { ex: HttpExchange ->
            try {
                if (delayMs > 0) Thread.sleep(delayMs)
                val bytes = body.toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(status, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            } finally {
                ex.close()
            }
        }
        srv.start()
        server = srv
        return "http://127.0.0.1:" + srv.address.port + "/v1"
    }

    private fun chatBody(content: String): String =
        """{"choices":[{"message":{"role":"assistant","content":${JStr(content)}}}]}"""

    private fun JStr(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    @AfterTest
    fun cleanup() {
        server?.stop(0)
        tmp.deleteRecursively()
    }

    @Test
    fun switchOffSendsNoRequest() = runBlocking {
        val store = newStore(extract = false)
        // 端点故意指向 127.0.0.1:1（必然连不上）：只要真发请求就会失败，用 skipped=off 证明没发
        val ex = newExtractor(store, "http://127.0.0.1:1/v1")
        val st = ex.run("我下周三去杭州出差", "好的，记下了")
        assertEquals("off", st.skipped)
        assertTrue(st.ok)
        assertEquals(0, store.facts().activeRows().size)
    }

    @Test
    fun highConfidenceFactGoesStraightToFacts() = runBlocking {
        val store = newStore()
        val base = startServer(
            200,
            chatBody("""[{"ent":"我","pred":"车","val":"黑色途观","cat":"事实","conf":0.9}]"""),
        )
        val st = newExtractor(store, base).run("我的车是黑色途观", "好的")
        assertTrue(st.ok, st.summary())
        assertEquals(1, st.rows)
        assertEquals(1, st.insert)
        val rows = store.facts().activeRows()
        assertEquals(1, rows.size)
        assertEquals("车", rows[0].pred)
        assertEquals("黑色途观", rows[0].value)
        assertEquals("llm", rows[0].src)
        assertEquals(0, st.added) // 直写不进 proposals
    }

    @Test
    fun lowConfidenceFactGoesToProposals() = runBlocking {
        val store = newStore()
        val base = startServer(
            200,
            chatBody("""[{"ent":"我","pred":"口味","val":"好像喜欢辣的","cat":"偏好","conf":0.5}]"""),
        )
        val st = newExtractor(store, base).run("随便聊聊", "嗯")
        assertTrue(st.ok, st.summary())
        assertEquals(1, st.proposal)
        assertEquals(1, st.added)
        assertEquals(0, store.facts().activeRows().size)
        assertTrue(store.read("proposals").contains("喜欢辣的"), store.read("proposals"))
    }

    @Test
    fun sameValueTouchesWithoutDroppingManualTrust() = runBlocking {
        val store = newStore()
        // 手动写入 trust=1.0 的事实
        store.facts().put("我", "车", "黑色途观", "我的车是黑色途观", "fact", "tool", "", 1.0, 0L, NOW)
        val base = startServer(
            200,
            chatBody("""[{"ent":"我","pred":"车","val":"黑色途观","cat":"事实","conf":0.9}]"""),
        )
        val st = newExtractor(store, base).run("我的车是黑色途观", "对")
        assertTrue(st.ok, st.summary())
        assertEquals(1, st.touch)
        val row = store.facts().active("我", "车")
        assertEquals(1.0, row!!.trust) // TOUCH 传 trust=0，不降级手动值
    }

    @Test
    fun parseFailureRecordsError() = runBlocking {
        val store = newStore()
        val base = startServer(200, chatBody("今天天气不错"))
        val st = newExtractor(store, base).run("聊天气", "是啊")
        assertTrue(!st.ok)
        assertTrue(st.error.contains("解析"), st.error)
        assertTrue(store.lastError().contains("解析"), store.lastError())
    }

    @Test
    fun httpErrorRecordsError() = runBlocking {
        val store = newStore()
        val base = startServer(500, """{"error":"boom"}""")
        val st = newExtractor(store, base).run("随便说点什么", "好")
        assertTrue(!st.ok)
        assertTrue(st.error.contains("HTTP 500"), st.error)
    }

    @Test
    fun weeklyDateIsResolvedToRealWeekday() = runBlocking {
        // 旧实现：「下周三」→「2026-12-20三」(多留一个字、日期差 4 天)；bot 修正为真实周三。
        val store = newStore()
        val base = startServer(
            200,
            chatBody("""[{"ent":"我","pred":"行程","val":"下周三去杭州出差","cat":"计划","conf":0.9}]"""),
        )
        val st = newExtractor(store, base).run("我下周三去杭州出差", "好")
        assertTrue(st.ok, st.summary())
        val v = store.facts().activeRows().single().value ?: ""
        val expected = Norm.weekIso("下周", 3, NOW) + "去杭州出差"
        assertEquals(expected, v)
        assertTrue(!v.contains("周三"), v)
    }

    @Test
    fun singleFlightSecondCallSkipsBusy() = runBlocking {
        val store = newStore()
        val base = startServer(
            200,
            chatBody("""[{"ent":"我","pred":"车","val":"黑色途观","cat":"事实","conf":0.9}]"""),
            delayMs = 300,
        )
        val ex = newExtractor(store, base)
        val a = async { ex.run("我的车是黑色途观", "好") }
        delay(50) // 确保第一单已持锁进入 HTTP
        val b = async { ex.run("我的车是黑色途观", "好") }
        val (ra, rb) = awaitAll(a, b).let { it[0] to it[1] }
        assertTrue(ra.ok && ra.insert == 1, ra.summary())
        assertEquals("busy", rb.skipped)
    }

    /** vc61：抽取模型漏 pred（用 cat「事实」兜底）→ 从 value 反推谓词并走近义键覆盖旧值；
     *  同事项多条双轨行（(我,配偶生日) 与 (我老婆,生日)）一并 supersede。 */
    @Test
    fun genericPredRefinedFromValueAndSupersedesSimilar() = runBlocking {
        val store = newStore()
        val b1 = store.facts().put(
            "我", "配偶生日", "3月5日", "3月5日", FactLogic.kindOf("事实"), "user", "", 1.0, 0L, NOW,
        )
        val b2 = store.facts().put(
            "我老婆", "生日", "4月6日", "4月6日", FactLogic.kindOf("事实"), "llm", "", 0.65, 0L, NOW,
        )
        assertTrue(b1.isNotEmpty() && b2.isNotEmpty())
        val base = startServer(
            200,
            chatBody("""[{"ent":"我","pred":"事实","val":"老婆生日是5月8日","cat":"事实","conf":0.9}]"""),
        )
        val st = newExtractor(store, base).run("我老婆的生日是5月8日", "好的")
        assertTrue(st.ok, st.summary())
        val actives = store.facts().activeRows()
        assertEquals(1, actives.size, "两条旧双轨行都必须被覆盖")
        // 入库键对齐 hit 的键（activeRows 按 created 序，hit=(我,配偶生日)），旧的 3月5日 被 supersede
        assertEquals("配偶生日", actives.single().pred)
        assertEquals("老婆生日是5月8日", actives.single().value)
        assertEquals(1, st.replace, st.summary())
    }
}
