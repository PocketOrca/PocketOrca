package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.agent.newKtorClient
import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.port.MapFlagStore
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files

/**
 * vc68：抽取直写收紧。背景=1222 串扰排查（「沙丘3」混入测试期记忆）：
 *  ① 模型自报 conf 偏宽松，线上直写阈值 0.7→0.85（LIVE_AUTO_CONF，只影响 routeSimilar 路径；
 *     route()/actFor() 默认阈值不动，保 golden 对拍等价）。
 *  ② 抽取只喂 user 发言，reply 不进 prompt（回答是模型措辞，不是用户的事实）。
 */
class Vc68ExtractionGateTest {

    private var server: HttpServer? = null
    private val tmp: File = Files.createTempDirectory("vc68-test").toFile()

    @AfterTest
    fun cleanup() {
        server?.stop(0)
        tmp.deleteRecursively()
    }

    private fun newStore(extract: Boolean = true): MemoStore = MemoStore(
        FileMemoFiles(tmp),
        MapFlagStore(mapOf("memoExtract" to extract)),
        createJvmDb(),
    ) { 1765600000000L }

    private fun startServer(status: Int, content: String, capture: StringBuilder? = null): String {
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/v1/chat/completions") { ex: HttpExchange ->
            try {
                capture?.append(ex.requestBody.readBytes().decodeToString())
                val resp = """{"choices":[{"message":{"content":${jsonStr(content)}}}]}"""
                val out = resp.toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(status, out.size.toLong())
                ex.responseBody.use { it.write(out) }
            } finally {
                ex.close()
            }
        }
        srv.start()
        server = srv
        return "http://127.0.0.1:" + srv.address.port + "/v1"
    }

    private fun jsonStr(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    private fun newExtractor(store: MemoStore, base: String): FactExtractor {
        val client = newKtorClient()
        return FactExtractor(store, client, baseUrl = { base }, bearer = { null }, now = { 1765600000000L })
    }

    @Test
    fun conf075NoLongerWritesDirectly() = runBlocking {
        // 旧阈值 0.7 会直写；新线上阈值 0.85 → 降级 proposals
        val store = newStore()
        val base = startServer(
            200,
            """[{"ent":"我","pred":"车","val":"黑色途观","cat":"事实","conf":0.75}]""",
        )
        val st = newExtractor(store, base).run("我的车是黑色途观", "好的")
        assertTrue(st.ok, st.summary())
        assertEquals(1, st.proposal, "conf=0.75 应落 proposals")
        assertEquals(0, st.insert)
        assertEquals(0, store.facts().activeRows().size)
    }

    @Test
    fun conf085StillWritesDirectly() = runBlocking {
        val store = newStore()
        val base = startServer(
            200,
            """[{"ent":"我","pred":"车","val":"黑色途观","cat":"事实","conf":0.85}]""",
        )
        val st = newExtractor(store, base).run("我的车是黑色途观", "好的")
        assertTrue(st.ok, st.summary())
        assertEquals(1, st.insert)
        assertEquals(0, st.proposal)
    }

    @Test
    fun replyIsNotSentToExtractor() = runBlocking {
        val seen = StringBuilder()
        val store = newStore()
        val base = startServer(200, "无", seen)
        newExtractor(store, base).run(
            "我下周三去杭州出差",
            "回应文本绝不能出现在抽取请求里NextWeekMarker7f3d",
        )
        val body = seen.toString()
        assertTrue(body.contains("杭州"), "user 发言必须进抽取 prompt")
        assertTrue(!body.contains("NextWeekMarker7f3d"), "reply 不许进抽取 prompt")
    }
}
