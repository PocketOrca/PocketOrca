package com.pocketorca.bot.core.agent

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 模块 D 执行纪律：工具失败自动重试 1 次 / 空结果证据回读兜底 / 轮数上限。
 *
 * 与 [AgentLoopFakeServerTest] 的分工：那个测试对拍旧 Java 语义（retryOnFailure=false），
 * 这里测的是 BRIEF-v0.1.0 **新增**的行为，用可控假端点数请求。
 */
class AgentDisciplineTest {

    private class Harness(
        val responses: List<String>,
        val tool: suspend (name: String, args: String) -> String,
        val maxRounds: Int = AgentLoop.MAX_ROUNDS,
        val retryOnFailure: Boolean = true,
    ) {
        val requests = mutableListOf<String>()
        val chunks = mutableListOf<String>()
        val toolLines = mutableListOf<String>()
        var doneStatus = "<none>"
        var doneStats = "<none>"
        val idx = AtomicInteger(0)

        fun run() {
            val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            srv.createContext("/v1/chat/completions") { ex ->
                try {
                    requests += ex.requestBody.readBytes().toString(Charsets.UTF_8)
                    val body = responses[minOf(idx.getAndIncrement(), responses.size - 1)].toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.set("Content-Type", "text/event-stream")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.write(body)
                } finally {
                    ex.close()
                }
            }
            srv.start()
            val listener = object : AgentApi.Listener {
                override fun onChunk(text: String) { chunks += text }
                override fun onReasoning(text: String) {}
                override fun onTool(line: String) { toolLines += line }
                override fun onDone(status: String, statsJson: String) {
                    doneStatus = status
                    doneStats = statsJson
                }
            }
            val toolPort = object : ToolPort {
                override suspend fun call(name: String, argsJson: String): String = tool(name, argsJson)
            }
            try {
                val session = AgentSession()
                session.beginAttempt()
                runBlocking {
                    AgentLoopRunner(
                        url = "http://127.0.0.1:${srv.address.port}/v1/chat/completions",
                        bodyJson = BODY,
                        bearer = null,
                        session = session,
                        llm = KtorLlmPort(newKtorClient()),
                        tools = toolPort,
                        memory = null,
                        listener = listener,
                        retryOnFailure = retryOnFailure,
                        maxRounds = maxRounds,
                    ).execute()
                }
            } finally {
                srv.stop(0)
            }
        }
    }

    // 第一轮调 note，第二轮给最终答案
    private val oneToolRound = listOf(
        sse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"note","arguments":"{\"text\":\"明天开会\"}"}}]},"finish_reason":"tool_calls"}]}"""),
        sse("""{"choices":[{"delta":{"content":"已完成。"},"finish_reason":"stop"}]}"""),
    )

    @Test
    fun maxRoundsStays16() {
        // BRIEF 定 3 轮，用户 1213 决定保持 16（记偏差）；这条测试防有人顺手改回 3 而不自知
        assertEquals(16, AgentLoop.MAX_ROUNDS)
    }

    @Test
    fun failedToolRetriesOnceBeforeFeedingBack() {
        val calls = AtomicInteger(0)
        val h = Harness(oneToolRound, tool = { _, _ ->
            if (calls.incrementAndGet() == 1) "工具「note」执行出错：磁盘已满" else "已写入便签：明天开会"
        })
        h.run()
        assertEquals(2, calls.get(), "失败后必须重试一次")
        assertEquals(2, h.requests.size, "重试不应多开一轮 LLM 请求")
        assertTrue(h.toolLines.any { it.contains("自动重试一次") }, "工具行要如实显示重试: ${h.toolLines}")
        assertTrue(h.requests[1].contains("已写入便签"), "第二轮要把重试成功的结果回读给模型")
        assertTrue(!h.requests[1].contains("已自动重试 1 次仍失败"), "重试已成功，不该再标失败")
    }

    @Test
    fun retryStillFailingIsMarkedAndNotLooped() {
        val calls = AtomicInteger(0)
        val h = Harness(oneToolRound, tool = { _, _ ->
            calls.incrementAndGet()
            "工具「note」执行出错：磁盘已满"
        })
        h.run()
        assertEquals(2, calls.get(), "只重试一次，不无限重试")
        assertTrue(h.requests[1].contains("已自动重试 1 次仍失败"), "两次都失败须明确告知模型别再调")
    }

    @Test
    fun emptyToolResultGetsEvidenceFallback() {
        val h = Harness(oneToolRound, tool = { _, _ -> "" })
        h.run()
        assertTrue(h.requests[1].contains("工具没有返回内容"), "空结果不许静默进上下文")
        assertTrue(h.requests[1].contains("不要编造"))
    }

    @Test
    fun roundLimitStopsAndReports() {
        // 每轮都要求调工具（参数不同，避开同参熔断），到 maxRounds 必须停
        val h = Harness(
            responses = listOf(toolCall("{\"n\":1}"), toolCall("{\"n\":2}"), toolCall("{\"n\":3}")),
            tool = { _, _ -> "ok" },
            maxRounds = 3,
        )
        h.run()
        assertEquals(3, h.requests.size, "maxRounds=3 只发 3 次请求")
        assertEquals("200", h.doneStatus)
        assertTrue(h.chunks.any { it.contains("工具循环已达上限 3 轮") }, "要明示停止原因: ${h.chunks}")
    }

    private companion object {
        val BODY = """{"model":"local","stream":true,"tools":[{"type":"function","function":{"name":"note","parameters":{"type":"object"}}}],"messages":[{"role":"system","content":"S0"},{"role":"user","content":"记一下：明天开会"}]}"""

        fun sse(json: String): String = "data: $json\n\ndata: [DONE]\n\n"

        /** 固定 id 但参数可变的工具调用轮（同参第二次会触发熔断，轮数上限测试用不同参数）。 */
        fun toolCall(args: String): String =
            sse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_n","type":"function","function":{"name":"note","arguments":"${args.replace("\"", "\\\"")}"}}]},"finish_reason":"tool_calls"}]}""")
    }
}
