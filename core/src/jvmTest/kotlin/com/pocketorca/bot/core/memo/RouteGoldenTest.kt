package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.memo.GoldenSupport.jsonEquivalent
import com.pocketorca.bot.core.memo.GoldenSupport.loadArray
import com.pocketorca.bot.core.memo.GoldenSupport.strOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * RouteLogic 平移等价对拍：golden 由旧 Java 在 JVM 上跑出（tools/golden/probe-route.sh）。
 * 附带 FactLogic.line 的 [测] 来源分层回归（vc240P–T）。
 */
class RouteGoldenTest {

    @Test
    fun matchesLegacyRoute() {
        val cases = loadArray("/golden/route.json")
        assertTrue(cases.size >= 25, "golden 用例数异常: ${cases.size}")
        val failures = mutableListOf<String>()
        for ((idx, el) in cases.withIndex()) {
            val o = el as JsonObject
            val call = o.strOrNull("call")!!
            var actual: String? = null
            var expected: String? = null
            when (call) {
                "consts" -> actual = listOf(
                    RouteLogic.AUTO_CONF, RouteLogic.INSERT, RouteLogic.TOUCH, RouteLogic.REPLACE,
                    RouteLogic.PROPOSAL, RouteLogic.TRUST_LLM, RouteLogic.TRUST_ACCEPTED
                ).joinToString("|")
                "actFor" -> actual = RouteLogic.actFor(rowOf(o["row"]), factOf(o["hit"]))
                "findHit" -> {
                    val actives = (o["actives"] as JsonArray).map { if (it is JsonNull) null else factOf(it) }
                    actual = RouteLogic.findHit(rowOf(o["row"]), actives)?.pred ?: "null"
                }
                "route" -> {
                    val rowsEl = o["rows"]
                    val rows = if (rowsEl is JsonNull) null else (rowsEl as JsonArray).map { if (it is JsonNull) null else rowOf(it) }
                    val actives = (o["actives"] as JsonArray).map { if (it is JsonNull) null else factOf(it) }
                    val outJson = buildJsonArray {
                        for (a in RouteLogic.route(rows, actives)) add(
                            buildJsonObject {
                                put("act", a.act)
                                put("ent", a.row!!.ent)
                                put("pred", a.row!!.pred)
                                put("val", a.row!!.value)
                                put("hitPred", a.hit?.pred)
                                put("hitVal", a.hit?.value)
                            }
                        )
                    }.toString()
                    actual = outJson
                    expected = (o["out"] as JsonArray).toString()
                }
                "line" -> {
                    val r = FactLogic.Row()
                    r.ent = "我"; r.pred = "城市"; r.value = "北京"; r.kind = "fact"
                    r.src = o.strOrNull("src")!!
                    r.trust = (o["trust"] as JsonPrimitive).content.toDouble()
                    actual = FactLogic.line(r, o.strOrNull("mark"))
                }
                else -> throw AssertionError("未知 call: $call")
            }
            val exp = expected ?: (o.strOrNull("out") ?: "null")
            if (!jsonEquivalent(actual, exp)) {
                failures.add("case#$idx call=$call note=${o.strOrNull("note")} expected=$exp actual=$actual")
            }
        }
        assertEquals(0, failures.size, "对拍不等 ${failures.size} 条:\n" + failures.take(6).joinToString("\n"))
    }

    private fun rowOf(el: kotlinx.serialization.json.JsonElement?): ExtractLogic.Row? {
        if (el == null || el is JsonNull) return null
        val o = el as JsonObject
        return ExtractLogic.Row(
            o.strOrNull("ent"), o.strOrNull("pred"), o.strOrNull("val"), o.strOrNull("cat"),
            (o["conf"] as JsonPrimitive).content.toDouble()
        )
    }

    private fun factOf(el: kotlinx.serialization.json.JsonElement?): FactLogic.Row? {
        if (el == null || el is JsonNull) return null
        val o = el as JsonObject
        val r = FactLogic.Row()
        r.ent = o.strOrNull("ent") ?: ""
        r.pred = o.strOrNull("pred") ?: ""
        r.value = o.strOrNull("val") ?: ""
        r.src = o.strOrNull("src") ?: ""
        r.trust = (o["trust"] as JsonPrimitive).content.toDouble()
        return r
    }
}
