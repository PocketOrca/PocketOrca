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
        val userText: String = "记一下：明天开会",
        val preCalc: com.pocketorca.bot.core.memo.ActionIntent.CalcHit? = null,
        val budget: RunBudget = RunBudget(),
        val clock: () -> Long = { System.currentTimeMillis() },
        val preSatisfied: Set<String> = emptySet(),
    ) {
        val requests = mutableListOf<String>()
        val chunks = mutableListOf<String>()
        val toolLines = mutableListOf<String>()
        var doneStatus = "<none>"
        var doneStats = "<none>"
        val idx = AtomicInteger(0)

        fun body(): String = bodyJson(userText)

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
                        bodyJson = body(),
                        bearer = null,
                        session = session,
                        llm = KtorLlmPort(newKtorClient()),
                        tools = toolPort,
                        memory = null,
                        listener = listener,
                        retryOnFailure = retryOnFailure,
                        maxRounds = maxRounds,
                        preCalc = preCalc,
                        budget = budget,
                        clock = clock,
                        preSatisfied = preSatisfied,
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
        val h = Harness(
            listOf(calcCall("{\"expr\":\"1+1\"}"), sse("""{"choices":[{"delta":{"content":"已完成。"},"finish_reason":"stop"}]}""")),
            tool = { _, _ ->
                if (calls.incrementAndGet() == 1) "工具「calc」执行出错：磁盘已满" else "= 2"
            },
        )
        h.run()
        assertEquals(2, calls.get(), "失败后必须重试一次")
        assertEquals(2, h.requests.size, "重试不应多开一轮 LLM 请求")
        assertTrue(h.toolLines.any { it.contains("自动重试一次") }, "工具行要如实显示重试: ${h.toolLines}")
        assertTrue(h.requests[1].contains("= 2"), "第二轮要把重试成功的结果回读给模型")
        assertTrue(!h.requests[1].contains("已自动重试 1 次仍失败"), "重试已成功，不该再标失败")
    }

    @Test
    fun retryStillFailingIsMarkedAndNotLooped() {
        val calls = AtomicInteger(0)
        val h = Harness(
            listOf(calcCall("{\"expr\":\"1+1\"}"), sse("""{"choices":[{"delta":{"content":"没算出来"},"finish_reason":"stop"}]}""")),
            tool = { _, _ ->
                calls.incrementAndGet()
                "工具「calc」执行出错：磁盘已满"
            },
        )
        h.run()
        assertEquals(2, calls.get(), "只重试一次，不无限重试")
        assertTrue(h.requests[1].contains("已自动重试 1 次仍失败"), "两次都失败须明确告知模型别再调")
    }

    @Test
    fun writeToolsAreNotRetried() {
        // P2-1：note/remember 是写操作，失败重试会翻倍写入 → 一律不重试
        val calls = AtomicInteger(0)
        val h = Harness(oneToolRound, tool = { _, _ ->
            calls.incrementAndGet()
            "工具「note」执行出错：磁盘已满"
        })
        h.run()
        assertEquals(1, calls.get(), "写工具失败不许重试")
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
        // P0-2：内部文案走状态行（onTool），不进用户正文
        assertTrue(h.toolLines.any { it.contains("已到工具轮数上限（3 轮）") }, "状态行要明示停止原因: ${h.toolLines}")
        assertTrue(h.chunks.none { it.contains("工具循环已达上限") }, "内部文案不许进正文: ${h.chunks}")
    }

    // ------------------------------------------------------ D1-T3 硬预算

    @Test
    fun toolCallBudgetStopsBeforeThirdCall() {
        // maxToolCalls=2：第 3 次调用前停，done=200，stats 记 tool_calls:2
        val responses = List(5) { i -> toolCall("{\"n\":${i + 1}}") }
        val h = Harness(responses, tool = { _, _ -> "ok" }, budget = RunBudget(maxToolCalls = 2))
        h.run()
        assertEquals("200", h.doneStatus)
        assertTrue(h.doneStats.contains("\"tool_calls\":2"), "stats 要记 tool_calls=2: ${h.doneStats}")
        assertTrue(h.toolLines.any { it.contains("已触发预算上限") && it.contains("工具调用数") }, "状态行要点名维度: ${h.toolLines}")
        assertTrue(h.chunks.none { it.contains("预算上限") }, "内部文案不许进正文: ${h.chunks}")
    }

    @Test
    fun wallBudgetStopsWithInjectedClock() {
        // 可注入时钟（不 sleep）：时钟步进 400s > maxWallMs=300s → 第 1 轮开始即停
        var fake = 0L
        val h = Harness(
            listOf(toolCall("{\"n\":1}"), sse("""{"choices":[{"delta":{"content":"完成。"},"finish_reason":"stop"}]}""")),
            tool = { _, _ -> "ok" },
            budget = RunBudget(maxWallMs = 300_000),
            clock = { fake += 400_000; fake },
        )
        h.run()
        assertEquals("200", h.doneStatus)
        assertTrue(h.toolLines.any { it.contains("已触发预算上限") && it.contains("总时长") }, "要点名时长维度: ${h.toolLines}")
        assertTrue(h.doneStats.contains("wall_ms"), "stats 要含 wall_ms: ${h.doneStats}")
    }

    @Test
    fun statsCarryToolCallsAndRounds() {
        val h = Harness(oneToolRound, tool = { _, _ -> "已记到便签：明天开会" })
        h.run()
        assertTrue(h.doneStats.contains("\"tool_calls\":1"), "${h.doneStats}")
        assertTrue(h.doneStats.contains("\"rounds\":2"), "两轮（工具轮+终答轮）: ${h.doneStats}")
        assertTrue(h.doneStats.contains("wall_ms"), "${h.doneStats}")
    }

// ------------------------------------------------------ D1-T5 确定性写入对审计可见

    @Test
    fun preSatisfiedRememberIsNotFlaggedAsLie() {
        // WriteIntent 直写 remember 成功 → preSatisfied 对审计可见，模型回「已记住」不触发更正
        val calls = mutableListOf<String>()
        val h = Harness(
            responses = listOf(sse("""{"choices":[{"delta":{"content":"已记住：我的车是黑色途观"},"finish_reason":"stop"}]}""")),
            tool = { name, args ->
                calls += "$name $args"
                "已记住：我的车是黑色途观"
            },
            userText = "记住我的车是黑色途观，顺便问下明天天气",
            preSatisfied = setOf("remember"),
        )
        h.run()
        assertEquals(0, calls.size, "不许补执行 remember: $calls")
        assertTrue(h.chunks.none { it.contains("更正") }, "不许误判谎报: ${h.chunks}")
    }

    @Test
    fun noPreSatisfiedAndNoRememberStillCorrected() {
        // 回归旧行为：本轮无 remember 成功记录，模型宣称「已记住」仍触发更正
        val calls = mutableListOf<String>()
        val h = Harness(
            responses = listOf(sse("""{"choices":[{"delta":{"content":"已记住：我的车是黑色途观"},"finish_reason":"stop"}]}""")),
            tool = { name, args ->
                calls += "$name $args"
                "已记住：我的车是黑色途观"
            },
            userText = "记住我的车是黑色途观，顺便问下明天天气",
        )
        h.run()
        assertTrue(calls.isNotEmpty(), "应补执行 remember: $calls")
        assertTrue(h.chunks.any { it.contains("更正") }, "必须更正: ${h.chunks}")
    }

    // ------------------------------------------------------ M4 产物断言：已保存但没调 save_artifact

    @Test
    fun artifactClaimWithoutSaveToolIsCorrected() {
        // M4：终答宣称「已保存」但本轮无 save_artifact 成功 → 更正，且不凭空补写产物
        val calls = mutableListOf<String>()
        val h = Harness(
            responses = listOf(sse("""{"choices":[{"delta":{"content":"已保存：杭州游记（artifact:1 #abcd1234）"},"finish_reason":"stop"}]}""")),
            tool = { name, args ->
                calls += "$name $args"
                "ok"
            },
            userText = "帮我写一篇文章介绍杭州",
        )
        h.run()
        assertEquals(0, calls.size, "正文要模型重出，不得自动补 write: $calls")
        val all = h.chunks.joinToString("")
        assertTrue(all.contains("更正"), "必须更正: $all")
        assertTrue(all.contains("没有保存成功") && all.contains("产物"), "要如实说没落成产物: $all")
    }

    @Test
    fun artifactClaimAfterSaveToolSuccessIsNotFlagged() {
        // 模型本轮真调了 save_artifact → successTools 可见 → 回执带指针不触发更正
        val saveCall = sse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"save_artifact","arguments":"{\"title\":\"杭州游记\",\"kind\":\"article\",\"content\":\"正文\"}"}}]}}],"finish_reason":"tool_calls"}]}""")
        val h = Harness(
            responses = listOf(saveCall, sse("""{"choices":[{"delta":{"content":"已保存：杭州游记（artifact:1 #abcd1234）"},"finish_reason":"stop"}]}""")),
            tool = { _, _ -> "已保存：杭州游记（artifact:1 #abcd1234）" },
            userText = "帮我写一篇文章介绍杭州",
        )
        h.run()
        assertTrue(h.chunks.none { it.contains("更正") }, "save_artifact 已成功不该误判: ${h.chunks}")
    }

    @Test
    fun artifactClaimWithPreSatisfiedSaveIsNotFlagged() {
        // 确定性直存路径把 save_artifact 放进 preSatisfied → 模型回「已写好」不触发更正
        val h = Harness(
            responses = listOf(sse("""{"choices":[{"delta":{"content":"文章已写好，已存为产物 artifact:3 #beef0001"},"finish_reason":"stop"}]}""")),
            tool = { _, _ -> "ok" },
            userText = "写一篇关于杭州秋天的短文",
            preSatisfied = setOf("save_artifact"),
        )
        h.run()
        assertTrue(h.chunks.none { it.contains("更正") }, "preSatisfied 应免谎报: ${h.chunks}")
    }

    // ------------------------------------------------------ P0-2 熔断收敛

    @Test
    fun repeatedSameCallConvergesWithinFourRequests() {
        // D1-T2：同参同结果——第 2 次真执行（探测进展），第 3 次起回放，第 4 次判 Stuck 停（≤4 个请求）
        val responses = List(6) { toolCall("{\"n\":1}") }
        val h = Harness(responses, tool = { _, _ -> "ok" })
        h.run()
        assertTrue(h.requests.size <= 4, "同参刷屏必须收敛，实际请求数=${h.requests.size}")
        assertTrue(h.toolLines.any { it.contains("复用上次结果") }, "回放路径要标注: ${h.toolLines}")
        assertTrue(h.toolLines.any { it.contains("重复循环") }, "要点明卡死收敛: ${h.toolLines}")
        assertEquals("200", h.doneStatus)
    }

    @Test
    fun alternatingABCallsAreStopped() {
        // D1-T2：A,B,A,B 交替（旧熔断完全拦不住）→ 4 个事件内判 Stuck，≤6 轮收敛
        val responses = List(8) { i -> toolCall("{\"n\":${(i % 2) + 1}}") }
        val h = Harness(responses, tool = { _, _ -> "ok" })
        h.run()
        assertTrue(h.requests.size <= 6, "交替刷屏必须收敛，实际请求数=${h.requests.size}")
        assertTrue(h.toolLines.any { it.contains("重复循环") }, "要点明交替卡死: ${h.toolLines}")
        assertEquals("200", h.doneStatus)
    }

    @Test
    fun sameCallWithProgressingObservationIsNotBlocked() {
        // D1-T2：同工具同参但 observation 每次不同（有进展）→ 不熔断，正常走到轮数上限
        val responses = List(4) { toolCall("{\"n\":1}") }
        val calls = AtomicInteger(0)
        val h = Harness(responses, tool = { _, _ -> "结果-" + calls.incrementAndGet() }, maxRounds = 3)
        h.run()
        assertTrue(h.toolLines.none { it.contains("重复循环") }, "有进展不许熔断: ${h.toolLines}")
        assertTrue(h.toolLines.any { it.contains("已到工具轮数上限") }, "由轮数上限收敛: ${h.toolLines}")
    }

    @Test
    fun repeatedFailingCallStopsWithRetryHint() {
        // D1-T2：失败重复走 errorRepeatLimit=3，停且提示不重复刷
        val responses = List(6) { calcCall("{\"expr\":\"1+1\"}") }
        val h = Harness(responses, tool = { _, _ -> "工具「calc」执行出错：磁盘已满" })
        h.run()
        assertTrue(h.requests.size <= 4, "失败重复必须收敛，实际请求数=${h.requests.size}")
        assertTrue(h.toolLines.any { it.contains("重复循环") }, "要点明失败卡死: ${h.toolLines}")
        assertTrue(h.requests[1].contains("已自动重试 1 次仍失败"), "重试提示要如实反馈给模型")
        assertEquals("200", h.doneStatus)
    }

    // ------------------------------------------------------ P0-1 谎报改写

    @Test
    fun lieAboutNoteIsCorrectedAndCatchUpExecuted() {
        val calls = mutableListOf<String>()
        val h = Harness(
            responses = listOf(sse("""{"choices":[{"delta":{"content":"已记到便签：明天买牛奶"},"finish_reason":"stop"}]}""")),
            tool = { name, args ->
                calls += "$name $args"
                "已记到便签：明天买牛奶"
            },
            userText = "记到便签：明天买牛奶",
        )
        h.run()
        assertEquals(1, calls.size, "应补执行一次 note")
        assertTrue(calls[0].startsWith("note"), "补执行应是 note: $calls")
        assertTrue(calls[0].contains("明天买牛奶"), "补执行内容来自用户原话: $calls")
        assertTrue(h.chunks.any { it.contains("更正") && it.contains("补写成功") }, "必须更正并说明已补写: ${h.chunks}")
        assertTrue(h.toolLines.any { it.contains("宣称") }, "状态行要点出拦截: ${h.toolLines}")
    }

    @Test
    fun truthfulToolCallIsNotCorrected() {
        val h = Harness(oneToolRound, tool = { _, _ -> "已记到便签：明天开会" })
        h.run()
        assertTrue(h.chunks.none { it.contains("更正") }, "有成功 note 调用时不许误杀: ${h.chunks}")
    }

    // ------------------------------------------------------ P0-1 本地计算校正

    @Test
    fun localCalcResultAppendedWhenModelDidNotCallCalc() {
        val h = Harness(
            responses = listOf(sse("""{"choices":[{"delta":{"content":"一共 118 元"},"finish_reason":"stop"}]}""")),
            tool = { _, _ -> "" },
            preCalc = com.pocketorca.bot.core.memo.ActionIntent.CalcHit("88*77", "6776"),
        )
        h.run()
        assertTrue(h.chunks.any { it.contains("本地计算：88*77 = 6776") }, "终答数值不对时必须补本地确定值: ${h.chunks}")
    }

    @Test
    fun localCalcNotDuplicatedWhenAnswerAlreadyCorrect() {
        val h = Harness(
            responses = listOf(sse("""{"choices":[{"delta":{"content":"6776"},"finish_reason":"stop"}]}""")),
            tool = { _, _ -> "" },
            preCalc = com.pocketorca.bot.core.memo.ActionIntent.CalcHit("88*77", "6776"),
        )
        h.run()
        assertTrue(h.chunks.none { it.contains("本地计算") }, "答案已含正确值时不重复: ${h.chunks}")
    }

    private companion object {
        fun bodyJson(userText: String): String =
            "{\"model\":\"local\",\"stream\":true,\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"note\",\"parameters\":{\"type\":\"object\"}}}],\"messages\":[{\"role\":\"system\",\"content\":\"S0\"},{\"role\":\"user\",\"content\":\"" + userText + "\"}]}"

        fun sse(json: String): String = "data: $json\n\ndata: [DONE]\n\n"

        fun calcCall(args: String): String =
            sse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_c","type":"function","function":{"name":"calc","arguments":"${args.replace("\"", "\\\"")}"}}]},"finish_reason":"tool_calls"}]}""")

        /** 固定 id 但参数可变的工具调用轮（同参第二次会触发熔断，轮数上限测试用不同参数）。 */
        fun toolCall(args: String): String =
            sse("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_n","type":"function","function":{"name":"note","arguments":"${args.replace("\"", "\\\"")}"}}]},"finish_reason":"tool_calls"}]}""")
    }
}
