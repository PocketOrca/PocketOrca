package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.memo.GoldenSupport.loadArray
import com.pocketorca.bot.core.memo.GoldenSupport.long
import com.pocketorca.bot.core.memo.GoldenSupport.strOrNull
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * MemoryWindows 平移等价对拍：golden 由旧 rag/MemoryWindows 在 JVM 上跑出
 * （tools/golden/probe-memwin.sh，-Duser.timezone=Asia/Shanghai）。
 * ts=0 的 header 走真实时钟 → 只校验格式，不比对文本。
 */
class MemoryWindowsGoldenTest {

    private val TZ = TimeZone.of("Asia/Shanghai")

    @Test
    fun matchesLegacyWindows() {
        val cases = loadArray("/golden/memwin.json")
        assertTrue(cases.size >= 15, "golden 用例数异常: ${cases.size}")
        val failures = mutableListOf<String>()
        for ((idx, el) in cases.withIndex()) {
            val o = el as JsonObject
            val call = o.strOrNull("call")!!
            when (call) {
                "consts" -> assertEquals(
                    "700|main", listOf(MemoryWindows.MAX_CHARS, MemoryWindows.MAIN_CID).joinToString("|"),
                    "常量不一致"
                )
                "header" -> {
                    val ts = o.long("ts")
                    val actual = MemoryWindows.header(ts, o.strOrNull("role"), TZ)
                    if (ts > 0L) {
                        val exp = o.strOrNull("out")!!
                        if (actual != exp) failures.add("case#$idx header ts=$ts expected=$exp actual=$actual")
                    } else {
                        val re = Regex("^\\[\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2} user\\] $")
                        if (!re.matches(actual)) failures.add("case#$idx header(ts<=0) 格式异常: $actual")
                    }
                }
                "build" -> {
                    val turnsEl = o["turns"]
                    val turns = if (turnsEl is JsonNull) null else (turnsEl as JsonArray).map {
                        val t = it as JsonObject
                        MemoryWindows.Turn(t.long("id"), t.strOrNull("cid"), t.strOrNull("role"), t.strOrNull("content"), t.long("ts"))
                    }
                    val actual = buildJsonArray {
                        for (w in MemoryWindows.build(turns, (o["maxChars"] as kotlinx.serialization.json.JsonPrimitive).content.toInt(), TZ)) add(
                            buildJsonObject {
                                put("rel", w.rel)
                                put("text", w.text)
                                put("ts", w.ts)
                            }
                        )
                    }.toString()
                    val expected = (o["out"] as JsonArray).toString()
                    if (actual != expected) {
                        failures.add("case#$idx build note=${o.strOrNull("note")}\nexpected=$expected\nactual=$actual")
                    }
                }
                else -> throw AssertionError("未知 call: $call")
            }
        }
        assertEquals(0, failures.size, "对拍不等 ${failures.size} 条:\n" + failures.take(4).joinToString("\n"))
    }
}
