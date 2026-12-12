package com.pocketorca.bot.core.memo

import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 平移等价对拍：golden 由旧 Java `Norm.java` 在 JVM 上跑出（tools/golden/probe-norm.sh，
 * -Duser.timezone=Asia/Shanghai）。这里逐条重放，任何一条不等即红。
 *
 * 这是「行为等价」的硬证据，不是手写期望值。
 */
class NormGoldenTest {

    private val tz = TimeZone.of("Asia/Shanghai")

    private data class Case(val call: String, val input: String, val out: String)

    private fun loadCases(): List<Case> {
        val text = requireNotNull(javaClass.getResourceAsStream("/golden/norm.json")) {
            "缺少 golden/norm.json，先跑 tools/golden/probe-norm.sh"
        }.bufferedReader().use { it.readText() }
        return Json.parseToJsonElement(text).jsonArray.map { el ->
            val o = el.jsonObject
            Case(
                call = o.getValue("call").jsonPrimitive.content,
                input = o.getValue("in").jsonPrimitive.content,
                out = o.getValue("out").let { if (it is JsonPrimitive) it.content else it.toString() },
            )
        }
    }

    @Test
    fun matchesLegacyNormByteForByte() {
        val cases = loadCases()
        assertTrue(cases.size >= 60, "golden 用例数异常: ${cases.size}")
        val failures = mutableListOf<String>()
        for (c in cases) {
            val actual = when {
                c.call.startsWith("date@") -> {
                    val now = c.call.removePrefix("date@").toLong()
                    Norm.date(c.input, now, tz)
                }
                c.call == "text" -> Norm.text(c.input)
                c.call == "entity" -> Norm.entity(c.input)
                c.call == "entityIn" -> Norm.entityIn(c.input)
                c.call == "predicate" -> Norm.predicate(c.input)
                c.call == "predicateIn" -> Norm.predicateIn(c.input)
                c.call == "cnInt" -> Norm.cnInt(c.input).toString()
                c.call == "mmdd" -> Norm.mmdd(c.input.toLongOrNull() ?: Norm.isoToMs(c.input, tz), tz)
                c.call == "isoToMs" -> Norm.isoToMs(c.input, tz).toString()
                c.call == "msToIso" -> Norm.msToIso(c.input.toLong(), tz)
                else -> error("未知 call: ${c.call}")
            }
            if (actual != c.out) failures += "${c.call}('${c.input}') 旧=${c.out} 新=$actual"
        }
        assertEquals(emptyList(), failures, "与旧实现不一致 ${failures.size} 条")
    }
}
