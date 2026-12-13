package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.memo.GoldenSupport.bool
import com.pocketorca.bot.core.memo.GoldenSupport.int
import com.pocketorca.bot.core.memo.GoldenSupport.jsonEquivalent
import com.pocketorca.bot.core.memo.GoldenSupport.loadArray
import com.pocketorca.bot.core.memo.GoldenSupport.long
import com.pocketorca.bot.core.memo.GoldenSupport.strOrNull
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ExtractLogic 平移等价对拍：golden 由旧 Java 在 JVM 上跑出（tools/golden/probe-extract.sh，
 * -Duser.timezone=Asia/Shanghai）。absolutize/clean 显式传 Asia/Shanghai。
 *
 * 解析失败的 error 原文含 org.json 的异常类名，common 层无法复刻 → 比对 errKind 分类，
 * 三条稳定文案（空回复/无数组/截断）的原文由 ExtractLogicTest 单独钉死。
 */
class ExtractGoldenTest {

    private val TZ = TimeZone.of("Asia/Shanghai")
    private val NOW = 1797037200000L

    @Test
    fun matchesLegacyExtract() {
        val cases = loadArray("/golden/extract.json")
        assertTrue(cases.size >= 100, "golden 用例数异常: ${cases.size}")
        val failures = mutableListOf<String>()
        for ((idx, el) in cases.withIndex()) {
            val o = el as JsonObject
            val call = o.strOrNull("call")!!
            var actual: String? = null
            var expected: String? = null
            when (call) {
                "sysMd5" -> actual = GoldenSupport.md5(ExtractLogic.SYS)
                "consts" -> actual = listOf(
                    ExtractLogic.MAX_INPUT_CHARS, ExtractLogic.HEAD_CHARS, ExtractLogic.TAIL_CHARS,
                    ExtractLogic.MAX_VAL_CHARS
                ).joinToString("|") + "|" + ExtractLogic.MIN_CONF + "|" + ExtractLogic.DEFAULT_CONF
                "clipInput" -> actual = ExtractLogic.clipInput(str(o, "user"), str(o, "reply"))
                "buildPrompt" -> actual = ExtractLogic.buildPrompt(
                    str(o, "user"), str(o, "reply"), str(o, "today")
                )
                "stripFence" -> actual = ExtractLogic.stripFence(str(o, "in"))
                "parse" -> {
                    val raw = str(o, "in")
                    val p = ExtractLogic.parse(raw)
                    val parsed = buildJsonObject {
                        put("rows", rowsJson(p.rows))
                        put("dropped", p.dropped)
                        put("failed", p.failed())
                        put("errKind", errKind(p.error))
                    }.toString()
                    val want = buildJsonObject {
                        put("rows", o["rows"] as JsonArray)
                        put("dropped", o.int("dropped"))
                        put("failed", o.bool("failed"))
                        put("errKind", o.strOrNull("errKind")!!)
                    }.toString()
                    actual = parsed
                    expected = want
                }
                "absolutize" -> actual = ExtractLogic.absolutize(str(o, "in"), o.long("ms"), TZ)
                "catOf" -> actual = ExtractLogic.catOf(str(o, "in"))
                "clean" -> {
                    actual = rowsJson(ExtractLogic.clean(rowsOf(o["in"] as JsonArray), NOW, TZ)).toString()
                    expected = (o["rows"] as JsonArray).toString()
                }
                "confStr" -> actual = ExtractLogic.confStr((o["conf"] as JsonPrimitive).content.toDouble())
                "stripConf" -> actual = ExtractLogic.stripConf(str(o, "in"))
                "toLine" -> {
                    val r = ExtractLogic.Row(
                        str(o, "ent"), str(o, "pred"), str(o, "val"), str(o, "cat"),
                        (o["conf"] as JsonPrimitive).content.toDouble()
                    )
                    actual = ExtractLogic.toLine(r, str(o, "mmdd"))
                }
                "extractEndpoint" -> actual = ExtractClient.endpoint(str(o, "base"))
                "extractBody" -> actual = ExtractClient.body(str(o, "user"), str(o, "reply"), str(o, "today"))
                else -> throw AssertionError("未知 call: $call")
            }
            val exp = expected ?: (o.strOrNull("out") ?: "null")
            if (!jsonEquivalent(actual, exp)) {
                failures.add("case#$idx call=$call in=${o["in"]} expected=$exp actual=$actual")
            }
        }
        assertEquals(0, failures.size, "对拍不等 ${failures.size} 条:\n" + failures.take(6).joinToString("\n"))
    }

    /* ---- helpers ---- */

    private fun str(o: JsonObject, key: String): String? =
        if (o[key] == null || o[key] is kotlinx.serialization.json.JsonNull) null else o.strOrNull(key)

    private fun rowsJson(rows: List<ExtractLogic.Row>) = buildJsonArray {
        for (r in rows) add(
            buildJsonObject {
                put("ent", r.ent)
                put("pred", r.pred)
                put("val", r.value)
                put("cat", r.cat)
                put("conf", num(r.conf))
            }
        )
    }

    /** org.json numberToString：整数值写成整数（1.0 → 1），否则按 Double.toString。 */
    private fun num(d: Double): JsonPrimitive {
        val l = d.toLong()
        return if (l.toDouble() == d) JsonPrimitive(l) else JsonPrimitive(d)
    }

    private fun rowsOf(arr: JsonArray): List<ExtractLogic.Row> = arr.map {
        val o = it as JsonObject
        ExtractLogic.Row(
            o.strOrNull("ent"), o.strOrNull("pred"), o.strOrNull("val"), o.strOrNull("cat"),
            (o["conf"] as JsonPrimitive).content.toDouble()
        )
    }

    /** 与旧 errKind 口径一致（见 ExtractProbe.errKind）。 */
    private fun errKind(error: String): String = when {
        error.isEmpty() -> ""
        error.startsWith("空回复") -> "empty"
        error.contains("没有 JSON 数组") -> "no-array"
        error.contains("截断") -> "truncated"
        error.startsWith("JSON 解析失败") -> "json-error"
        else -> "other:$error"
    }
}
