package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import com.pocketorca.bot.core.memo.GoldenSupport
import com.pocketorca.bot.core.memo.GoldenSupport.bool
import com.pocketorca.bot.core.memo.GoldenSupport.int
import com.pocketorca.bot.core.memo.GoldenSupport.jsonEquivalent
import com.pocketorca.bot.core.memo.GoldenSupport.long
import com.pocketorca.bot.core.memo.GoldenSupport.strOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * BC-4a 平移等价对拍：golden 由旧 Java（ApiBase/CompactLogic/AgentLoop/HttpLlmPort/CompactClient）
 * 在 JVM 上真跑出（tools/golden/probe-agent.sh）。禁手写期望值。
 *
 * 比较口径：
 *  - 结构化输出（JSON 文本）按 JSON 结构比 —— 旧 golden 由 JSON-java 录制，其键序是 HashMap 序，
 *    与 Kotlin 插入序不同，但值必须全等；
 *  - 标量/手拼字符串（norm/estTokens/statsFrom/slimResult…）按字节比。
 */
class AgentGoldenTest {

    private val structured = setOf(
        "modelsJson", "withCtx", "compact", "compact3", "compactToolHistory",
        "assembleToolCalls", "summaryMessages", "summaryBody", "withAborted",
    )

    @Test
    fun matchesLegacyAgentLogic() {
        val cases = GoldenSupport.loadArray("/golden/agent.json")
        assertTrue(cases.size >= 200, "golden 用例数异常: ${cases.size}")
        val failures = mutableListOf<String>()
        for (el in cases) {
            val o = el.jsonObject
            val call = o.strOrNull("call")!!
            val out = o.strOrNull("out") ?: "null"
            val actual: String = when (call) {
                "norm" -> ApiBase.norm(o.strOrNull("base"))
                "ctxOf" -> ApiBase.ctxOf(jobj(o.strOrNull("item"))).toString()
                "modelsJson" -> ApiBase.modelsJson(o.strOrNull("body"))
                "modelsJsonCount" -> {
                    val s = o.strOrNull("body") ?: ""
                    val body = if (s.startsWith("<")) BIG_MODELS_BODY else s
                    val parsed = parseJson(ApiBase.modelsJson(body)) as JArr
                    parsed.length().toString()
                }
                "propsCtx" -> ApiBase.propsCtx(o.strOrNull("body")).toString()
                "withCtx" -> ApiBase.withCtx(o.strOrNull("body"), o.int("ctx"))
                "propsUrl" -> ApiBase.propsUrl(o.strOrNull("base"))
                "estTokens" -> CompactLogic.estTokens(o.strOrNull("text")).toString()
                "estTokensMsgs" -> CompactLogic.estTokens(jarr(o["msgs"])).toString()
                "pct" -> CompactLogic.pct(o.int("used"), o.int("ctx")).toString()
                "needCompact" -> CompactLogic.needCompact(o.int("used"), o.int("ctx")).toString()
                "compact" -> CompactLogic.compact(jarr(o["msgs"]), nullIfNullLiteral(o.strOrNull("summary"))).toString()
                "compact3" -> CompactLogic.compact(
                    jarr(o["msgs"]), nullIfNullLiteral(o.strOrNull("summary")), o.int("maxTokens"),
                ).toString()
                "summaryBudget" -> CompactLogic.summaryBudget(o.int("ctx")).toString()
                "transcript" -> CompactLogic.transcript(jarr(o["msgs"]))
                "transcriptMax" -> CompactLogic.transcript(jarr(o["msgs"]), o.int("maxTokens"))
                "summarySystem" -> CompactLogic.summarySystem()
                "summaryMessages" -> CompactLogic.summaryMessages(nullIfNullLiteral(o.strOrNull("transcript"))).toString()
                "summaryBody" -> {
                    val msgs = CompactLogic.summaryMessages(nullIfNullLiteral(o.strOrNull("transcript")))
                    CompactLogic.summaryBody(msgs, o.int("maxTokens"))
                }
                "compactToolHistory" -> {
                    val msgs = jarr(o["msgs"])!!
                    AgentLoop.compactToolHistory(msgs)
                    msgs.toString()
                }
                "slimResult" -> AgentLoop.slimResult(o.strOrNull("raw"), o.strOrNull("tool"))
                "assembleToolCalls" -> {
                    val acc = ArrayList<JObj>()
                    SseParse.assembleToolCalls(jarr(o["frags"]), acc)
                    val a = JArr()
                    for (x in acc) a.put(x)
                    a.toString()
                }
                "deltaPiece" -> SseParse.deltaPiece(jobj(o.strOrNull("delta")))
                "reasoningPiece" -> SseParse.reasoningPiece(jobj(o.strOrNull("delta")))
                "statsFrom" -> SseParse.statsFrom(
                    jobj(o.strOrNull("chunk")), o.long("elapsed"), o.long("firstTok"),
                )
                "withAborted" -> SseParse.withAborted(o.strOrNull("stats"), o.bool("aborted")) ?: "null"
                "extractContent" -> CompactClient.extractContent(o.strOrNull("resp")) ?: "null"
                else -> error("未知 call: $call")
            }
            val ok = if (call in structured) jsonEquivalent(out, actual) else out == actual
            if (!ok) failures += "[$call] ${describe(o)} 旧=$out 新=$actual"
        }
        assertTrue(failures.isEmpty(), "BC-4a 对拍失败 ${failures.size} 条：\n" + failures.joinToString("\n"))
    }

    private fun describe(o: JsonObject): String =
        (o["base"] ?: o["body"] ?: o["item"] ?: o["text"] ?: o["raw"] ?: o["delta"] ?: o["resp"] ?: o["summary"] ?: o["msgs"])
            ?.toString() ?: ""

    private fun nullIfNullLiteral(s: String?): String? = if (s == null || s == "null") null else s

    private fun jarr(el: JsonElement?): JArr? = when {
        el == null || el is JsonNull -> null
        el is JsonPrimitive && el.isString ->
            if (el.content == "null") null else parseJson(el.content) as? JArr
        el is JsonArray -> GoldenSupport.run { el.toJArr() }
        else -> error("不是数组: $el")
    }

    private fun jobj(s: String?): JObj? {
        if (s == null || s == "null") return null
        val t = s.trim()
        if (!t.startsWith("{")) return null
        return parseJson(t) as? JObj
    }

    private companion object {
        /** probe 里 201 条模型列表被存成占位符，重放时同构重建。 */
        val BIG_MODELS_BODY: String = buildString {
            append("{\"data\":[")
            for (i in 0 until 201) {
                if (i > 0) append(',')
                append("{\"id\":\"m").append(i).append("\"}")
            }
            append("]}")
        }
    }
}
