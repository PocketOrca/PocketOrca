package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.memo.GoldenSupport.bool
import com.pocketorca.bot.core.memo.GoldenSupport.int
import com.pocketorca.bot.core.memo.GoldenSupport.jsonEquivalent
import com.pocketorca.bot.core.memo.GoldenSupport.long
import com.pocketorca.bot.core.memo.GoldenSupport.strOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * FactLogic 平移等价对拍：golden 由旧 Java FactLogic 在 JVM 上跑出（probe-logic.sh）。
 * 行渲染的日期用 ts=0（空 mmdd），避免把机器时区混进「行为等价」证据。
 */
class FactLogicGoldenTest {

    @Test
    fun matchesLegacyFactLogic() {
        val cases = GoldenSupport.loadArray("/golden/factlogic.json")
        assertTrue(cases.size >= 40, "golden 用例数异常: ${cases.size}")
        val failures = mutableListOf<String>()
        for (el in cases) {
            val o = el.jsonObject
            val call = o.strOrNull("call")!!
            val out = o.strOrNull("out") ?: "null"
            val actual: String = when (call) {
                "parse" -> entryJson(FactLogic.parse(o.strOrNull("in"))).toString()
                "parseAll" -> JArr().also { a ->
                    for (e in FactLogic.parseAll(o.strOrNull("in"))) a.put(entryJson(e))
                }.toString()
                "kindOf" -> FactLogic.kindOf(o.strOrNull("in"))
                "catOf" -> FactLogic.catOf(o.strOrNull("in"))
                "catOfLine" -> FactLogic.catOfLine(o.strOrNull("in"))
                "line" -> GoldenSupport.normNoteRender(FactLogic.line(rowOf(o["row"]!!.jsonObject), o.strOrNull("mark")))
                "render" -> GoldenSupport.normNoteRender(FactLogic.render(rowsOf(o["rows"] as JsonArray)))
                "decide" -> FactLogic.decide(o.strOrNull("old"), o.strOrNull("new"), o.strOrNull("src"))
                "residentScore" -> FactLogic.residentScore(
                    (o["trust"] as JsonPrimitive).content.toDouble(), o.long("hits"),
                    o.long("updated"), o.long("created"), o.long("now"),
                ).toString()
                "decayDue" -> FactLogic.decayDue(
                    (o["trust"] as JsonPrimitive).content.toDouble(), o.long("hits"),
                    o.long("updated"), o.long("now"),
                ).toString()
                "uuidV7" -> FactLogic.uuidV7(o.long("ms"), o.long("a"), o.long("b"))
                "plan" -> {
                    val rows = rowsOf(o["rows"] as JsonArray)
                    val ops = FactLogic.plan(rows, o.strOrNull("md"), o.long("now"))
                    val arr = JArr()
                    for (op in ops) {
                        val j = JObj().put("kind", op.kind)
                        j.put("entry", op.entry?.let { entryJson(it) })
                        j.put("old", op.old?.let { rowJson(it) })
                        arr.put(j)
                    }
                    arr.toString()
                }
                "planSummary" -> {
                    val rows = rowsOf(o["rows"] as JsonArray)
                    FactLogic.planSummary(FactLogic.plan(rows, o.strOrNull("md"), o.long("now")))
                }
                else -> error("未知 call: $call")
            }
            if (!jsonEquivalent(actual, out)) failures += "$call 旧=$out 新=$actual"
        }
        assertEquals(emptyList(), failures, "与旧实现不一致 ${failures.size} 条")
    }

    private fun entryJson(e: FactLogic.Entry): JObj = JObj()
        .put("cat", e.cat).put("mmdd", e.mmdd).put("ent", e.ent).put("pred", e.pred)
        .put("val", e.value).put("src", e.src).put("raw", e.raw).put("ok", e.ok)

    private fun rowOf(o: JsonObject): FactLogic.Row {
        val r = FactLogic.Row()
        r.ent = o.strOrNull("ent") ?: ""
        r.pred = o.strOrNull("pred") ?: ""
        r.value = o.strOrNull("val")
        r.kind = o.strOrNull("kind") ?: "fact"
        r.src = o.strOrNull("src") ?: "user"
        r.trust = (o["trust"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: 0.5
        r.ts = (o["ts"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
        r.id = o.strOrNull("id") ?: ""
        r.updated = (o["updated"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
        r.created = (o["created"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
        r.hits = (o["hits"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L
        r.superseded = (o["superseded"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
        r.pending = (o["pending"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
        r.deleted = (o["deleted"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
        return r
    }

    private fun rowJson(r: FactLogic.Row): JObj = JObj()
        .put("ent", r.ent).put("pred", r.pred).put("val", r.value)
        .put("kind", r.kind).put("src", r.src).put("trust", r.trust).put("ts", r.ts)
        .put("id", r.id).put("updated", r.updated).put("created", r.created).put("hits", r.hits)
        .put("superseded", r.superseded).put("pending", r.pending).put("deleted", r.deleted)

    private fun rowsOf(a: JsonArray): List<FactLogic.Row> = a.map { rowOf(it.jsonObject) }
}
