package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.memo.GoldenSupport.bool
import com.pocketorca.bot.core.memo.GoldenSupport.int
import com.pocketorca.bot.core.memo.GoldenSupport.jsonEquivalent
import com.pocketorca.bot.core.memo.GoldenSupport.long
import com.pocketorca.bot.core.memo.GoldenSupport.md5
import com.pocketorca.bot.core.memo.GoldenSupport.strOrNull
import com.pocketorca.bot.core.memo.GoldenSupport.stringListOrNull
import com.pocketorca.bot.core.memo.GoldenSupport.toJArr
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * InjectLogic 平移等价对拍：golden 由旧 Java InjectLogic 在 JVM 上跑出
 * （tools/golden/probe-logic.sh，时区 Asia/Shanghai）。逐条重放，任何一条字节不等即红。
 */
class InjectGoldenTest {

    private val tz = TimeZone.of("Asia/Shanghai")

    @Test
    fun matchesLegacyInjectLogic() {
        val cases = GoldenSupport.loadArray("/golden/inject.json")
        assertTrue(cases.size >= 50, "golden 用例数异常: ${cases.size}")
        val failures = mutableListOf<String>()
        for (el in cases) {
            val o = el.jsonObject
            val call = o.strOrNull("call")!!
            val out = o.strOrNull("out") ?: "null"
            val actual: String? = when (call) {
                "s0Md5" -> md5(InjectLogic.S0)
                "todayLine" -> InjectLogic.todayLine(o.long("ms"), tz)
                "isBlockText" -> InjectLogic.isBlockText(o.strOrNull("in")).toString()
                "stripS0" -> InjectLogic.stripS0(o.strOrNull("c"))
                "stripPrev" -> InjectLogic.stripPrev(o.strOrNull("c"), o.strOrNull("prev"))
                "stripTail" -> InjectLogic.stripTail(o.strOrNull("c"), o.strOrNull("s0"))
                "hasSystem" -> InjectLogic.hasSystem(o.msgs()).toString()
                "hasS0" -> InjectLogic.hasS0(o.msgs(), o.strOrNull("s0")).toString()
                "ensureSystem" -> {
                    val m = o.msgs(); val ret = InjectLogic.ensureSystem(m, o.strOrNull("s0"), o.strOrNull("prev"))
                    if (ret != o.int("ret")) failures += "ensureSystem ret 旧=${o.int("ret")} 新=$ret"
                    m?.toString() ?: "null"
                }
                "blockIndex" -> InjectLogic.blockIndex(o.msgs()).toString()
                "hasBlock" -> InjectLogic.hasBlock(o.msgs()).toString()
                "ensureBlock" -> {
                    val m = o.msgs(); val ret = InjectLogic.ensureBlock(m, o.strOrNull("block"))
                    if (ret != o.int("ret")) failures += "ensureBlock ret 旧=${o.int("ret")} 新=$ret"
                    m?.toString() ?: "null"
                }
                "removeBlock" -> { val m = o.msgs(); InjectLogic.removeBlock(m); m?.toString() ?: "null" }
                "removeAll" -> {
                    val m = o.msgs(); InjectLogic.removeAll(m, o.strOrNull("s0"), o.strOrNull("prev"))
                    m?.toString() ?: "null"
                }
                "needRefresh" -> InjectLogic.needRefresh(
                    o.bool("newSession"), o.bool("writeChanged"), o.bool("refreshNow"),
                    o.strOrNull("cachedQuery"), o.strOrNull("query"),
                    o.stringListOrNull("cachedHits"), o.stringListOrNull("newHits"),
                ).toString()
                "fieldsFromLine" -> JArr().also { a ->
                    for (f in InjectLogic.fieldsFromLine(o.strOrNull("line"), o.strOrNull("body"))) a.put(f)
                }.toString()
                else -> error("未知 call: $call")
            }
            if (!jsonEquivalent(actual ?: "null", out)) failures += "$call 旧=$out 新=${actual ?: "null"}"
        }
        assertEquals(emptyList(), failures, "与旧实现不一致 ${failures.size} 条")
    }

    private fun JsonObject.msgs(): JArr? {
        val v = this["msgs"] ?: return null
        if (v is kotlinx.serialization.json.JsonNull) return null
        return (v as kotlinx.serialization.json.JsonArray).toJArr()
    }
}
