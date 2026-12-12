package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.memo.GoldenSupport.bool
import com.pocketorca.bot.core.memo.GoldenSupport.int
import com.pocketorca.bot.core.memo.GoldenSupport.jsonEquivalent
import com.pocketorca.bot.core.memo.GoldenSupport.strOrNull
import com.pocketorca.bot.core.memo.GoldenSupport.stringListOrNull
import com.pocketorca.bot.core.memo.GoldenSupport.toJArr
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * MemoLogic 平移等价对拍：golden 由旧 Java MemoLogic 在 JVM 上跑出
 * （tools/golden/probe-logic.sh）。96 例覆盖 token 估算/条目/命中排序/块组装/规则抽取/编辑。
 */
class MemoLogicGoldenTest {

    @Test
    fun matchesLegacyMemoLogic() {
        val cases = GoldenSupport.loadArray("/golden/memologic.json")
        assertTrue(cases.size >= 80, "golden 用例数异常: ${cases.size}")
        val failures = mutableListOf<String>()
        for (el in cases) {
            val o = el.jsonObject
            val call = o.strOrNull("call")!!
            val out = o.strOrNull("out") ?: "null"
            val actual: String? = when (call) {
                "estTokens" -> MemoLogic.estTokens(o.strOrNull("in")).toString()
                "clipTokens" -> MemoLogic.clipTokens(o.strOrNull("in"), o.int("max"))
                "norm" -> MemoLogic.norm(o.strOrNull("in"))
                "clipChars" -> MemoLogic.clipChars(o.strOrNull("in"), o.int("max"))
                "formatEntry" -> MemoLogic.formatEntry(
                    o.strOrNull("cat"), o.strOrNull("mmdd"), o.strOrNull("text"), o.strOrNull("src"),
                )
                "entryLines" -> JArr().also { a -> for (x in MemoLogic.entryLines(o.strOrNull("in"))) a.put(x) }.toString()
                "bigrams" -> JArr().also { a -> for (x in MemoLogic.bigrams(o.strOrNull("in"))) a.put(x) }.toString()
                "hitScore" -> MemoLogic.hitScore(o.strOrNull("query"), o.strOrNull("line")).toString()
                "rankHits" -> JArr().also { a ->
                    for (x in MemoLogic.rankHits(o.strOrNull("query"), o.stringListOrNull("lines"), o.int("max"))) a.put(x)
                }.toString()
                "similarity" -> MemoLogic.similarity(o.strOrNull("a"), o.strOrNull("b")).toString()
                "bodyOf" -> MemoLogic.bodyOf(o.strOrNull("in"))
                "appendOrMerge" -> MemoLogic.appendOrMerge(o.strOrNull("md"), o.strOrNull("line")!!)
                "removeEntry" -> MemoLogic.removeEntry(o.strOrNull("md"), o.int("index")).toString()
                "entryAt" -> MemoLogic.entryAt(o.strOrNull("md"), o.int("index")).toString()
                "replaceEntry" -> MemoLogic.replaceEntry(o.strOrNull("md"), o.int("index"), o.strOrNull("line")!!).toString()
                "spliceBlock" -> MemoLogic.spliceBlock(o.strOrNull("content"), o.strOrNull("block"))
                "sentenceWith" -> MemoLogic.sentenceWith(o.strOrNull("text"), o.strOrNull("word")).toString()
                "extractRule" -> {
                    val r = MemoLogic.extractRule(o.strOrNull("in"))
                    if (r == null) "null" else JArr().put(r.category).put(r.text).put(r.lowConfidence.toString()).toString()
                }
                "lastUserText" -> MemoLogic.lastUserText(o.msgs())
                "hasBlock" -> MemoLogic.hasBlock(o.msgs()).toString()
                "applyBlock" -> { val m = o.msgs(); MemoLogic.applyBlock(m, o.strOrNull("block")); m?.toString() ?: "null" }
                "removeBlock" -> { val m = o.msgs(); MemoLogic.removeBlock(m); m?.toString() ?: "null" }
                "build" -> MemoLogic.build(
                    o.strOrNull("soul"), o.strOrNull("user"),
                    o.stringListOrNull("resident"), o.stringListOrNull("hits"),
                    o.int("version"), o.strOrNull("today"),
                ).toString()
                else -> error("未知 call: $call")
            }
            if (!jsonEquivalent(actual ?: "null", out)) failures += "$call(${o.strOrNull("name") ?: ""}) 旧=$out 新=${actual ?: "null"}"
        }
        assertEquals(emptyList(), failures, "与旧实现不一致 ${failures.size} 条")
    }

    private fun JsonObject.msgs(): JArr? {
        val v = this["msgs"] ?: return null
        if (v is JsonNull) return null
        return (v as JsonArray).toJArr()
    }
}
