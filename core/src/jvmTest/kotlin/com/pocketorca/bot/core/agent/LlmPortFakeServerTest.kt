package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.memo.GoldenSupport
import com.pocketorca.bot.core.memo.GoldenSupport.bool
import com.pocketorca.bot.core.memo.GoldenSupport.int
import com.pocketorca.bot.core.memo.GoldenSupport.jsonEquivalent
import com.pocketorca.bot.core.memo.GoldenSupport.strOrNull
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * BC-4b：假服务端回放对拍。
 *
 * 场景脚本 `tools/golden/scenarios/llmport.json` 两侧共用；golden 由旧 HttpLlmPort
 * 真跑录制（tools/golden/probe-llmport.sh），本测试用 KtorLlmPort 回放同一脚本，
 * 逐字段比对 LlmRound + Sink 派发序列。
 *
 * 唯一例外：statsJson 里的 total_ms / first_token_ms 是墙钟量（两侧必然不同），
 * 比对前剔除这两个键，其余（completion_tokens/prompt_tokens）必须全等。
 */
class LlmPortFakeServerTest {

    @Test
    fun matchesLegacyHttpLlmPort() {
        // 场景文件根是 {"scenarios":[...]}（GoldensSupport.loadArray 只吃数组，这里自行解包）
        val scenText = requireNotNull(LlmPortFakeServerTest::class.java.getResourceAsStream("/golden/llmport-scenarios.json")) {
            "缺少 llmport-scenarios.json，先跑 tools/golden/probe-llmport.sh"
        }.bufferedReader().use { it.readText() }
        val scens = (kotlinx.serialization.json.Json.parseToJsonElement(scenText) as kotlinx.serialization.json.JsonObject)["scenarios"] as kotlinx.serialization.json.JsonArray
        val golden = GoldenSupport.loadArray("/golden/llmport.json")
        assertTrue(scens.size >= 7, "场景数异常: ${scens.size}")
        assertTrue(scens.size == golden.size, "场景与 golden 数量不一致")

        val client = newKtorClient()
        val failures = mutableListOf<String>()
        try {
            for (i in 0 until scens.size) {
                val sc = scens[i].jsonObject
                val g = golden[i].jsonObject
                val name = sc.strOrNull("name")!!
                val body = sc.strOrNull("body")!!
                val status = sc.int("status")
                val ctype = sc.strOrNull("contentType") ?: "text/event-stream"
                val c = sc["call"]!!.jsonObject

                val srv = startServer(status, ctype, body)
                try {
                    val call = LlmCall(
                        url = "http://127.0.0.1:${srv.address.port}/v1/chat/completions",
                        body = "{\"messages\":[{\"role\":\"user\",\"content\":\"ping\"}]}",
                        bearer = null,
                        readTimeoutMs = c.int("readTimeoutMs"),
                        errClip = c.int("errClip"),
                        logTag = c.strOrNull("logTag"),
                        plain = c.bool("plain"),
                        logHttpErrorBody = c.bool("logHttpErrorBody"),
                    )
                    val deltas = mutableListOf<String>()
                    val reasonings = mutableListOf<String>()
                    val sink = object : Sink {
                        override fun onDelta(text: String) { deltas += text }
                        override fun onReasoning(text: String) { reasonings += text }
                    }
                    val r = runBlocking { KtorLlmPort(client).stream(call, AgentSession(), sink) }

                    fun check(field: String, expected: String, actual: String) {
                        if (expected != actual) failures += "[$name.$field] 旧=$expected 新=$actual"
                    }
                    check("status", g.int("status").toString(), r.status.toString())
                    check("error", g.strOrNull("error") ?: "null", r.error ?: "null")
                    check("content", g.strOrNull("content") ?: "", r.content.toString())
                    check("reasoning", g.strOrNull("reasoning") ?: "", r.reasoning.toString())
                    check("pieces", g.int("pieces").toString(), r.pieces.toString())
                    check("tokens", g.int("tokens").toString(), r.tokens.toString())
                    check("promptTokens", g.int("promptTokens").toString(), r.promptTokens.toString())
                    check("finishReason", g.strOrNull("finishReason") ?: "null", r.finishReason ?: "null")
                    if (!jsonEquivalent(g.strOrNull("toolCalls") ?: "[]", toolCallsJson(r))) {
                        failures += "[$name.toolCalls] 旧=${g.strOrNull("toolCalls")} 新=${toolCallsJson(r)}"
                    }
                    if (deltas != listOfStrings(g["deltas"].toString())) {
                        failures += "[$name.deltas] 旧=${g["deltas"]} 新=$deltas"
                    }
                    if (reasonings != listOfStrings(g["reasonings"].toString())) {
                        failures += "[$name.reasonings] 旧=${g["reasonings"]} 新=$reasonings"
                    }
                    val expStats = normStats(g.strOrNull("statsJson"))
                    val actStats = normStats(r.statsJson)
                    if (!jsonEquivalent(expStats ?: "null", actStats ?: "null")) {
                        failures += "[$name.statsJson] 旧=$expStats 新=$actStats"
                    }
                } finally {
                    srv.stop(0)
                }
            }
        } finally {
            client.close()
        }
        assertTrue(failures.isEmpty(), "BC-4b 假服务端回放失败 ${failures.size} 条：\n" + failures.joinToString("\n"))
    }

    private fun toolCallsJson(r: LlmRound): String {
        val arr = com.pocketorca.bot.core.json.JArr()
        for (t in r.toolCalls) arr.put(t)
        return arr.toString()
    }

    private fun listOfStrings(json: String): List<String> =
        (kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonArray)
            .map { (it as JsonPrimitive).content }

    /** 剔除墙钟字段后重排为固定形态，便于结构比对。 */
    private fun normStats(s: String?): String? {
        if (s == null) return null
        return try {
            val o = com.pocketorca.bot.core.json.parseJson(s) as? com.pocketorca.bot.core.json.JObj ?: return s
            val out = buildJsonObject {
                o.opt("completion_tokens")?.let { put("completion_tokens", JsonPrimitive((it as Number).toInt())) }
                o.opt("prompt_tokens")?.let { put("prompt_tokens", JsonPrimitive((it as Number).toInt())) }
            }
            out.toString()
        } catch (_: Throwable) {
            s
        }
    }

    private fun startServer(status: Int, contentType: String, body: String): HttpServer {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/v1/chat/completions") { ex ->
            try {
                ex.requestBody.readBytes()
                ex.responseHeaders.set("Content-Type", contentType)
                ex.sendResponseHeaders(status, bytes.size.toLong())
                ex.responseBody.write(bytes)
            } finally {
                ex.close()
            }
        }
        srv.start()
        return srv
    }
}
