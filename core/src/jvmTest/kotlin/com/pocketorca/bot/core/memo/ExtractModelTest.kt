package com.pocketorca.bot.core.memo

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
 * vc246：抽取请求的 model 必须跟主对话 Provider 一致。
 *
 * 背景：ExtractClient 曾把 model 硬编码 "local"，本地 llama.cpp 不校验所以一直没暴露，
 * 换在线 DeepSeek 后端就 400（记忆页「抽取失败：HTTP 400 … but you passed local」）。
 */
class ExtractModelTest {

    private val NOW = 1797132769145L
    private val tmp: File = createTempDir()
    private var server: HttpServer? = null

    @AfterTest
    fun tearDown() {
        server?.stop(0)
        tmp.deleteRecursively()
    }

    @Test
    fun defaultModelStaysLocalForLlamaCpp() {
        val b = ExtractClient.body("我", "好", "2026-12-13", null)
        assertTrue(b.contains("\"model\":\"local\""), b)
        assertTrue(b.contains("chat_template_kwargs"), "本地端点仍要关 thinking")
    }

    @Test
    fun blankModelFallsBackToLocal() {
        val b = ExtractClient.body("我", "好", "2026-12-13", "   ")
        assertTrue(b.contains("\"model\":\"local\""), b)
    }

    @Test
    fun onlineModelNameIsUsedAndThinkingKwargsDropped() {
        val b = ExtractClient.body("我", "好", "2026-12-13", "deepseek-flash")
        assertTrue(b.contains("\"model\":\"deepseek-flash\""), b)
        assertTrue(!b.contains("chat_template_kwargs"), "非本地端点不带厂商可能拒收的字段")
    }

    /** 端到端：FactExtractor 拿到的 model() 必须落到 HTTP 请求体里。 */
    @Test
    fun extractorSendsConfiguredModelName() {
        val seen = StringBuilder()
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/v1/chat/completions") { ex: HttpExchange ->
            try {
                val body = ex.requestBody.readBytes().decodeToString()
                synchronized(seen) { seen.append(body) }
                val resp = """{"choices":[{"message":{"content":"无"}}]}"""
                val out = resp.toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, out.size.toLong())
                ex.responseBody.use { it.write(out) }
            } finally {
                ex.close()
            }
        }
        srv.start()
        server = srv

        val base = "http://127.0.0.1:" + srv.address.port + "/v1"
        val store = MemoStore(
            FileMemoFiles(tmp),
            MapFlagStore(mapOf("memoExtract" to true)),
            createJvmDb(),
        ) { NOW }
        val client = com.pocketorca.bot.core.agent.newKtorClient()
        val ex = FactExtractor(
            store, client,
            baseUrl = { base },
            bearer = { "sk-test" },
            model = { "deepseek-flash" },
            now = { NOW },
        )
        runBlocking { ex.run("我叫张三", "好的") }

        val sent = synchronized(seen) { seen.toString() }
        assertTrue(sent.contains("\"model\":\"deepseek-flash\""), "请求体必须带真实模型名: $sent")
        assertEquals(false, sent.contains("chat_template_kwargs"), sent)
    }
}
