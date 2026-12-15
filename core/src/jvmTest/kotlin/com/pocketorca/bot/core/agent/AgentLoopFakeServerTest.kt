package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.memo.GoldenSupport
import com.pocketorca.bot.core.memo.GoldenSupport.int
import com.pocketorca.bot.core.memo.GoldenSupport.jsonEquivalent
import com.pocketorca.bot.core.memo.GoldenSupport.strOrNull
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * BC-4c：工具循环 mock 端点对拍。
 *
 * 场景 `tools/golden/scenarios/loop.json` 两侧共用；golden 由旧 AgentLoop 真跑录制
 * （tools/golden/probe-agent.sh → LoopProbe）。本测试用 [AgentLoopRunner] 回放同一脚本，
 * 比对：listener 事件序列（chunk/reasoning/tool）、done 状态、**每一轮实际发出的请求体**。
 *
 * 请求体按 JSON 结构比 —— 旧实现用 JSON-java（HashMap 键序），新实现插入序，语义必须全等。
 */
class AgentLoopFakeServerTest {

    @Test
    fun matchesLegacyAgentLoop() {
        val scenText = res("/golden/loop-scenarios.json")
        val scens = (Json.parseToJsonElement(scenText) as JsonObject)["scenarios"] as JsonArray
        val golden = GoldenSupport.loadArray("/golden/loop.json")
        assertTrue(scens.size >= 4, "场景数异常: ${scens.size}")
        assertTrue(scens.size == golden.size, "场景与 golden 数量不一致")

        val client = newKtorClient()
        val failures = mutableListOf<String>()
        try {
            for (i in 0 until scens.size) {
                val sc = scens[i].jsonObject
                val g = golden[i].jsonObject
                val name = sc.strOrNull("name")!!
                val responses = sc["responses"] as JsonArray
                val toolResults = sc["toolResults"] as JsonArray?
                val requests = mutableListOf<String>()
                val idx = AtomicInteger(0)

                val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
                srv.createContext("/v1/chat/completions") { ex ->
                    try {
                        requests += ex.requestBody.readBytes().toString(Charsets.UTF_8)
                        val cur = responses[minOf(idx.getAndIncrement(), responses.size - 1)].jsonObject
                        val body = cur.strOrNull("body")!!.toByteArray(Charsets.UTF_8)
                        val status = cur.int("status")
                        ex.responseHeaders.set("Content-Type", cur.strOrNull("contentType") ?: "text/event-stream")
                        ex.sendResponseHeaders(status, body.size.toLong())
                        ex.responseBody.write(body)
                    } finally {
                        ex.close()
                    }
                }
                srv.start()

                val chunks = mutableListOf<String>()
                val reasonings = mutableListOf<String>()
                val toolLines = mutableListOf<String>()
                var doneStatus = "<none>"
                var doneStats = "<none>"
                val listener = object : AgentApi.Listener {
                    override fun onChunk(text: String) { chunks += text }
                    override fun onReasoning(text: String) { reasonings += text }
                    override fun onTool(line: String) { toolLines += line }
                    override fun onDone(status: String, statsJson: String) {
                        doneStatus = status
                        doneStats = statsJson
                    }
                }
                val toolIdx = AtomicInteger(0)
                val tools = object : ToolPort {
                    override suspend fun call(name: String, argsJson: String): String {
                        if (toolResults == null) return "{\"ok\":true}"
                        val k = minOf(toolIdx.getAndIncrement(), toolResults.size - 1)
                        return (toolResults[k] as JsonPrimitive).content
                    }
                }

                try {
                    val session = AgentSession()
                    session.beginAttempt()
                    runBlocking {
                        AgentLoopRunner(
                            url = "http://127.0.0.1:${srv.address.port}/v1/chat/completions",
                            bodyJson = sc.strOrNull("body")!!,
                            bearer = null,
                            session = session,
                            llm = KtorLlmPort(client),
                            tools = tools,
                            memory = null,
                            listener = listener,
                            // 对拍旧 AgentLoop 语义：旧实现无「失败自动重试」（模块 D 新增行为），关掉才能逐请求等价
                            retryOnFailure = false,
                        ).execute()
                    }
                } finally {
                    srv.stop(0)
                }

                fun check(field: String, expected: String, actual: String) {
                    if (expected != actual) failures += "[$name.$field] 旧=$expected 新=$actual"
                }
                check("doneStatus", g.strOrNull("doneStatus") ?: "<none>", doneStatus)
                check("chunks", strings(g["chunks"]).toString(), chunks.toString())
                check("reasonings", strings(g["reasonings"]).toString(), reasonings.toString())
                check("tools", normToolLines(strings(g["tools"])).toString(), normToolLines(toolLines).toString())
                check("requestCount", strings(g["requests"]).size.toString(), requests.size.toString())
                val expStats = normStats(g.strOrNull("doneStats"))
                val actStats = normStats(doneStats)
                if (!jsonEquivalent(expStats, actStats)) failures += "[$name.doneStats] 旧=$expStats 新=$actStats"
                val expReqs = strings(g["requests"])
                for (j in expReqs.indices) {
                    if (j >= requests.size) break
                    if (!jsonEquivalent(expReqs[j], requests[j])) {
                        // D1-T2 归一化：重复收敛场景旧=熔断文案 新=回放文本，折成同一标记后再比
                        val oldN = normRequest(expReqs[j])
                        val newN = normRequest(requests[j])
                        if (oldN != newN && !jsonEquivalent(oldN, newN)) {
                            failures += "[$name.request[$j]] 旧=${expReqs[j]} 新=${requests[j]}"
                        }
                    }
                }
            }
        } finally {
            client.close()
        }
        assertTrue(failures.isEmpty(), "BC-4c 工具循环对拍失败 ${failures.size} 条：\n" + failures.joinToString("\n"))
    }

    /**
     * P0-2 有意偏差（docs/FIX-1213-P0.md）：熔断状态行文案由「工具调用重复熔断：…」改为
     * 「熔断（同参已拦截 N 次）」（内部长文案不再当模型提示 + 增加计数收敛）。
     * 旧 golden 保留旧文案：两边只把「熔断」段归一成同一标记，其余文案仍逐字比。
     * D1-T2 有意偏差（docs/FIX-DISCIPLINE-1215.md）：熔断换 StuckDetector——同参重复第 3 次
     * 起回放（状态行「重复调用，复用上次结果」），第 4 次判「检测到重复循环」停；工具消息
     * 内容由旧熔断文案变为回放文本。归一化把两边都折成同一标记。
     */
    private fun normToolLines(lines: List<String>): List<String> = lines
        .filter { !(it.contains("熔断") || it.contains("复用上次结果") || it.contains("重复循环")) }

    /**
     * D1-T2 归一化：重复收敛场景旧侧 tool 消息=熔断文案（无结果），新侧=回放上次结果
     * （或第 2 次真执行的真实结果）。把旧熔断文案折成「回放上一条 tool 结果」再比，
     * 与新语义「回放复用上次结果」等价；新侧回放标注后缀剥掉。
     */
    private fun normRequest(s: String): String {
        val marked = s.replace(
            "工具调用重复熔断：同一工具同一参数连续第二次，停止执行。请直接用已有信息回答，或换一种做法。",
            "<REPLAY>",
        )
        if (!marked.contains("<REPLAY>") && !marked.contains("（重复调用，复用上次结果）")) return marked
        val o = com.pocketorca.bot.core.json.parseJson(marked) as? com.pocketorca.bot.core.json.JObj ?: return marked
        val msgs = o.optJSONArray("messages") ?: return marked
        var lastTool = ""
        for (i in 0 until msgs.length()) {
            val m = msgs.optJSONObject(i) ?: continue
            if (m.optString("role") != "tool") continue
            val c = m.optString("content")
            when {
                c == "<REPLAY>" -> m.put("content", lastTool)
                c.endsWith("（重复调用，复用上次结果）") ->
                    m.put("content", c.removeSuffix("（重复调用，复用上次结果）"))
                else -> lastTool = c
            }
        }
        return o.toString()
    }

    private fun strings(el: kotlinx.serialization.json.JsonElement?): List<String> =
        if (el is JsonArray) el.map { (it as JsonPrimitive).content } else emptyList()

    private fun normStats(s: String?): String? {
        if (s == null || s == "<none>") return null
        return try {
            val o = com.pocketorca.bot.core.json.parseJson(s) as? com.pocketorca.bot.core.json.JObj ?: return s
            val out = com.pocketorca.bot.core.json.JObj()
            o.opt("completion_tokens")?.let { out.put("completion_tokens", (it as Number).toInt()) }
            o.opt("prompt_tokens")?.let { out.put("prompt_tokens", (it as Number).toInt()) }
            o.opt("aborted")?.let { out.put("aborted", it) }
            out.toString()
        } catch (_: Throwable) {
            s
        }
    }

    private fun res(path: String): String =
        requireNotNull(AgentLoopFakeServerTest::class.java.getResourceAsStream(path)) {
            "缺少 $path，先跑 tools/golden/probe-agent.sh"
        }.bufferedReader().use { it.readText() }
}
