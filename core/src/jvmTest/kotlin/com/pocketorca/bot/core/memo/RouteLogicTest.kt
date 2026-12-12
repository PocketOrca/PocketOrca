package com.pocketorca.bot.core.memo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * vc240 行为断言随迁（旧 LlamaLogicTest.testVc240 的 24 条，全部为行为断言，无源码断言）。
 */
class RouteLogicTest {

    private fun row(ent: String, pred: String, v: String, cat: String, conf: Double) =
        ExtractLogic.Row(ent, pred, v, cat, conf)

    private fun fact(ent: String, pred: String, v: String, src: String, trust: Double): FactLogic.Row {
        val r = FactLogic.Row()
        r.ent = ent; r.pred = pred; r.value = v; r.src = src; r.trust = trust
        return r
    }

    @Test
    fun vc240Matrix() {
        val hi = row("我", "籍贯", "北京", "事实", 0.9)
        val lo = row("我", "城市", "上海", "事实", 0.5)
        val edge = row("我", "职业", "安卓开发", "事实", 0.7)
        val old = fact("我", "城市", "北京", "user", 1.0)

        assertEquals(RouteLogic.INSERT, RouteLogic.actFor(hi, null), "vc240A: 无命中高置信→insert")
        assertEquals(RouteLogic.PROPOSAL, RouteLogic.actFor(lo, null), "vc240B: 无命中低置信→proposal")
        assertEquals(RouteLogic.INSERT, RouteLogic.actFor(edge, null), "vc240C: conf=0.7 边界→insert")

        val same = row("我", "城市", "北京", "事实", 0.8)
        assertEquals(RouteLogic.TOUCH, RouteLogic.actFor(same, old), "vc240D: 值相同→touch")
        val diff = row("我", "城市", "上海", "事实", 0.85)
        assertEquals(RouteLogic.REPLACE, RouteLogic.actFor(diff, old), "vc240E: 值不同高置信→replace")
        assertEquals(RouteLogic.PROPOSAL, RouteLogic.actFor(lo, old), "vc240F: 值不同低置信→proposal")
    }

    @Test
    fun vc240NormFold() {
        val oldEn = fact("我", "英文名", "Raymond", "user", 1.0)
        val enRow = row("我", "英文名", "raymond", "事实", 0.9)
        assertEquals(RouteLogic.TOUCH, RouteLogic.actFor(enRow, oldEn), "vc240G: 大小写差异归一后→touch")
        val enRow2 = row("我", "英文名", "Ｒａｙｍｏｎｄ", "事实", 0.9)
        assertEquals(RouteLogic.TOUCH, RouteLogic.actFor(enRow2, oldEn), "vc240H: 全角差异归一后→touch")
    }

    @Test
    fun vc240BatchRoute() {
        val hi = row("我", "籍贯", "北京", "事实", 0.9)
        val lo = row("我", "城市", "上海", "事实", 0.5)
        val old = fact("我", "城市", "北京", "user", 1.0)
        val oldEn = fact("我", "英文名", "Raymond", "user", 1.0)
        val actives = listOf(old, oldEn)
        val rows = listOf(hi, row("我", "城市", "北京", "事实", 0.8), row("我", "城市", "上海", "事实", 0.85), lo)
        val acts = RouteLogic.route(rows, actives)
        assertEquals(4, acts.size, "vc240I: route 4 行全产出")
        assertEquals(RouteLogic.INSERT, acts[0].act, "vc240J: route#1 insert")
        assertEquals(RouteLogic.TOUCH, acts[1].act, "vc240K: route#2 touch")
        assertSame(old, acts[1].hit, "vc240L: touch 带命中行")
        assertEquals(RouteLogic.REPLACE, acts[2].act, "vc240M: route#3 replace")
        assertEquals(RouteLogic.PROPOSAL, acts[3].act, "vc240N: route#4 proposal")
        assertEquals(0, RouteLogic.route(null, actives).size, "vc240O: route(null) 防御返空")
    }

    @Test
    fun vc240SourceTier() {
        val llmLo = fact("我", "城市", "北京", "llm", 0.65).also { it.kind = "fact" }
        assertTrue(FactLogic.line(llmLo).startsWith("- [测] "), "vc240P: llm 低信任无 mark→[测]")
        assertTrue(FactLogic.line(llmLo, "确").startsWith("- [测] "), "vc240Q: llm 低信任覆盖确→[测]")
        val llmHi = fact("我", "城市", "北京", "llm", 0.85).also { it.kind = "fact" }
        assertTrue(FactLogic.line(llmHi).startsWith("- [事实] "), "vc240R: llm 采纳后 trust 0.85→正常标签")
        val userLo = fact("我", "城市", "北京", "user", 0.5).also { it.kind = "fact" }
        assertTrue(FactLogic.line(userLo).startsWith("- [事实] "), "vc240S: user 来源不受 [测] 影响")
        assertTrue(FactLogic.line(llmLo, "可能").contains("(src:llm)"), "vc240T: [测] 行仍带 (src:llm) 后缀")
    }

    @Test
    fun vc240TrustAndProposalLine() {
        assertEquals(0.85, RouteLogic.TRUST_ACCEPTED, "vc240U: TRUST_ACCEPTED=0.85")
        assertEquals(0.65, RouteLogic.TRUST_LLM, "vc240V: TRUST_LLM=0.65")
        val lo = row("我", "城市", "上海", "事实", 0.5)
        val pl = ExtractLogic.toLine(lo, "12-10")
        assertTrue(pl.contains("(src:llm)") && pl.contains("conf=0.50"), "vc240W: 提案行显示 src:llm + conf")
        assertTrue(
            !ExtractLogic.stripConf(MemoLogic.bodyOf(pl)).contains("conf="),
            "vc240X: 采纳前 stripConf 剥净 conf"
        )
    }
}
