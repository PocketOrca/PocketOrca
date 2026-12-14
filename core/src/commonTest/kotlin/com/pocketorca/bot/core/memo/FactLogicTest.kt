package com.pocketorca.bot.core.memo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** FactLogic 行为单测（旧 LlamaLogicTest vc231/vc234/vc235/vc242 相关断言随迁）。 */
class FactLogicTest {

    private fun row(ent: String, pred: String, value: String, kind: String = "fact", src: String = "user", trust: Double = 0.5, ts: Long = 0) =
        FactLogic.Row().also {
            it.ent = ent; it.pred = pred; it.value = value; it.kind = kind; it.src = src; it.trust = trust; it.ts = ts
        }

    @Test
    fun parseStructuredLine() {
        val e = FactLogic.parse("- [偏好] 12-06 我：偏好 = 了吗 (src:import)")
        assertTrue(e.ok)
        assertEquals("偏好", e.cat)
        assertEquals("12-06", e.mmdd)
        assertEquals("我", e.ent)
        assertEquals("偏好", e.pred)
        assertEquals("了吗", e.value)
        assertEquals("import", e.src)

        val ascii = FactLogic.parse("- [偏好] 12-06 我: 偏好 = 了吗 (src:import)")
        assertEquals("了吗", ascii.value, "ASCII 冒号老行也能解析")

        // 没有实体/属性分隔符 → 不按结构化行解析（旧实现同样 ok=false），但 src 仍被剥出
        val noSrcMid = FactLogic.parse("- [事实] 12-06 我 说 (src:import) 然后呢")
        assertFalse(noSrcMid.ok)
        assertEquals("import", noSrcMid.src)

        val noMd = FactLogic.parse("- [事实] 妈妈：生日 = 三月十二")
        assertTrue(noMd.ok)
        assertEquals("", noMd.mmdd)
    }

    @Test
    fun parseRejectsMalformedLines() {
        val cases = listOf(
            "随便写一句不是条目",
            "- [事实] 12-06 缺等号",
            "- [事实] 12-06 ：生日 = 三月十二",
            "- [事实] 12-06 妈妈：生日 = ",
            "",
        )
        for (c in cases) {
            assertFalse(FactLogic.parse(c).ok, "不应解析成功: $c")
        }
        assertEquals("我", FactLogic.parse("- [偏好] 12-06 我: 偏好 = 了吗").ent)
    }

    @Test
    fun renderAndNoteRows() {
        val rows = listOf(
            row("妈妈", "生日", "三月十二", ts = 0),
            row("我", "备注", "随手记", kind = "note"),
        )
        assertEquals(
            "- [事实] 妈妈：生日 = 三月十二 (src:user)\n- [备忘] 随手记\n",
            FactLogic.render(rows),
        )
        // P0-1(1214)：note 行统一渲染 `- [备忘] 原句`（ts/updated=0 时无日期段）
        assertEquals("- [备忘] 随手记", FactLogic.line(rows[1], "确"))
        assertEquals("", FactLogic.line(null))
    }

    @Test
    fun llmLowTrustRowsTaggedAsMeasured() {
        val r = row("妈妈", "生日", "三月十二", src = "llm", trust = 0.65)
        assertTrue(FactLogic.line(r, "确").startsWith("- [测] "), "llm 且 trust<0.7 一律标 [测]")
        val r2 = row("妈妈", "生日", "三月十二", src = "llm", trust = 0.7)
        assertTrue(FactLogic.line(r2, "确").startsWith("- [确] "))
    }

    @Test
    fun decideSameReplaceConflict() {
        assertEquals(FactLogic.SAME, FactLogic.decide("三月十二", "三月十二 ", "user"))
        assertEquals(FactLogic.REPLACE, FactLogic.decide("三月十二", "三月十三", "user"))
        assertEquals(FactLogic.CONFLICT, FactLogic.decide("三月十二", "三月十三", "import"))
    }

    @Test
    fun residentScoreAndDecay() {
        val now = 1797037200000L
        val manual = FactLogic.residentScore(1.0, 0, now - 86400000L, 0, now)
        assertTrue(manual in 0.69..0.71, "trust=1 一天前 ≈ 0.70（实测 $manual）")
        assertTrue(FactLogic.decayDue(0.65, 0, now - 60L * 86400000L, now), "60 天整即命中")
        assertFalse(FactLogic.decayDue(0.65, 0, now - 60L * 86400000L + 1, now))
        assertFalse(FactLogic.decayDue(1.0, 0, now - 90L * 86400000L, now), "trust=1 永不衰减")
        assertFalse(FactLogic.decayDue(0.5, 1, now - 90L * 86400000L, now))
    }

    @Test
    fun planProducesInsertReplaceTombstoneNote() {
        val current = listOf(
            row("妈妈", "生日", "三月十二"),
            row("我", "城市", "杭州"),
        )
        val md = "- [事实] 12-06 妈妈：生日 = 三月十三 (src:user)\n前言保留\n- [事实] 12-06 我：咖啡 = 不加糖 (src:user)\n"
        val ops = FactLogic.plan(current, md, 1797037200000L)
        assertEquals(listOf(FactLogic.Op.REPLACE, FactLogic.Op.NOTE, FactLogic.Op.INSERT, FactLogic.Op.TOMBSTONE), ops.map { it.kind })
        assertEquals("妈妈", ops[0].old!!.ent)
        assertEquals("三月十三", ops[0].entry!!.value)
        assertEquals("错误", FactLogic.catOfLine("x [错误] y"))
    }

    @Test
    fun uuidV7FormatIsStable() {
        assertEquals("01a267c3-9280-7412-8abc-def123456789", FactLogic.uuidV7(1797037200000L, 0x1234L, 0x0ABCDEF123456789L))
        assertTrue(FactLogic.uuidV7(0, 0, 0).matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")))
    }
}
