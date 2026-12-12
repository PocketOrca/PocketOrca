package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.memo.GoldenSupport.bool
import com.pocketorca.bot.core.memo.GoldenSupport.int
import com.pocketorca.bot.core.memo.GoldenSupport.jsonEquivalent
import com.pocketorca.bot.core.memo.GoldenSupport.loadArray
import com.pocketorca.bot.core.memo.GoldenSupport.long
import com.pocketorca.bot.core.memo.GoldenSupport.strOrNull
import kotlinx.datetime.TimeZone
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
 * Recall（vc233 召回管线）平移等价对拍：golden 由旧 Java Recall 在 JVM 上跑出
 * （probe-logic.sh，-Duser.timezone=Asia/Shanghai）。parse/window 显式传 Asia/Shanghai。
 */
class RecallGoldenTest {

    private val TZ = TimeZone.of("Asia/Shanghai")

    @Test
    fun matchesLegacyRecall() {
        val cases = loadArray("/golden/recall.json")
        assertTrue(cases.size >= 80, "golden 用例数异常: ${cases.size}")
        val failures = mutableListOf<String>()
        for (el in cases) {
            val o = el as JsonObject
            val call = o.strOrNull("call")!!
            val idx = failures.size
            val out = o.strOrNull("out") ?: "null"
            val actual: String = when (call) {
                "parse" -> qJson(Recall.parse(if (o["in"] is JsonNull) null else o.strOrNull("in"), o.long("ms"), TZ)).toString()
                "score" -> {
                    val row = if (o["row"] is JsonNull) null else rowOf(o["row"] as JsonObject)
                    val q = if (o.strOrNull("q") == "null") null else qOf(o.strOrNull("q")!!)
                    Recall.score(row, q, o.long("ms")).toString()
                }
                "window" -> {
                    val t = o.long("t")
                    Recall.windowStart(o.strOrNull("w")!!, t, TZ).toString() + "," +
                        Recall.windowEnd(o.strOrNull("w")!!, t, TZ).toString()
                }
                "rank" -> {
                    val rows = if (o["rows"] is JsonNull) null else (o["rows"] as JsonArray).map { rowOf(it as JsonObject) }
                    val q = if (o.strOrNull("q") == "null") null else qOf(o.strOrNull("q")!!)
                    hitsJson(Recall.rank(rows, q, o.long("ms"), o.int("limit"))).toString()
                }
                "fallback" -> {
                    val rows = if (o["rows"] is JsonNull) null else (o["rows"] as JsonArray).map { rowOf(it as JsonObject) }
                    hitsJson(Recall.fallback(rows, o.long("ms"), o.int("max"))).toString()
                }
                else -> throw AssertionError("未知 call: $call")
            }
            if (!jsonEquivalent(actual, out)) {
                failures.add("case#$idx call=$call in=${o["in"]} expected=$out actual=$actual")
            }
        }
        assertEquals(0, failures.size, "对拍不等 ${failures.size} 条:\n" + failures.take(5).joinToString("\n"))
    }

    /* ---- helpers ---- */

    private fun qJson(q: Recall.Q): JsonObject = buildJsonObject {
        put("raw", q.raw)
        put("terms", buildJsonArray { q.terms.forEach { add(JsonPrimitive(it)) } })
        put("ents", buildJsonArray { q.ents.forEach { add(JsonPrimitive(it)) } })
        put("from", q.from)
        put("to", q.to)
    }

    private fun hitsJson(hits: List<Recall.Hit>) = buildJsonArray {
        for (h in hits) add(
            buildJsonObject {
                put("id", h.row.id)
                put("score", h.score)
                put("exact", h.exact)
            }
        )
    }

    /** 从 golden JSON 重建 Q（score/rank 只吃 terms/ents/from/to）。 */
    private fun qOf(json: String): Recall.Q {
        val o = kotlinx.serialization.json.Json.parseToJsonElement(json) as JsonObject
        val q = Recall.Q(o.strOrNull("raw"))
        for (t in o["terms"] as JsonArray) q.terms.add((t as kotlinx.serialization.json.JsonPrimitive).content)
        for (e in o["ents"] as JsonArray) q.ents.add((e as kotlinx.serialization.json.JsonPrimitive).content)
        q.from = o.long("from")
        q.to = o.long("to")
        return q
    }

    private fun rowOf(o: JsonObject): FactLogic.Row {
        val r = FactLogic.Row()
        r.id = o.strOrNull("id") ?: ""
        r.ent = o.strOrNull("ent") ?: ""
        r.pred = o.strOrNull("pred") ?: ""
        r.value = o.strOrNull("val")
        r.ts = o.long("ts")
        r.alias = o.strOrNull("alias") ?: ""
        r.kind = o.strOrNull("kind") ?: ""
        r.tags = o.strOrNull("tags") ?: ""
        r.src = o.strOrNull("src") ?: ""
        r.srcRef = o.strOrNull("srcRef") ?: ""
        r.trust = (o["trust"] as kotlinx.serialization.json.JsonPrimitive).content.toDouble()
        r.superseded = o.int("superseded")
        r.pending = o.int("pending")
        r.conflictOf = o.strOrNull("conflictOf") ?: ""
        r.created = o.long("created")
        r.updated = o.long("updated")
        r.lastHit = o.long("lastHit")
        r.hits = o.long("hits")
        r.deleted = o.int("deleted")
        r.deletedAt = o.long("deletedAt")
        return r
    }
}
