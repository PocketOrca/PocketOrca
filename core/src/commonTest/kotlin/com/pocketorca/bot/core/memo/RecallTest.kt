package com.pocketorca.bot.core.memo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * vc233 召回管线行为断言（自 LlamaLogicTest.testVc233 迁移，源码文本断言不迁）。
 * 与旧实现的数值等价由 RecallGoldenTest（probe-logic.sh 对拍）保证。
 */
class RecallTest {

    private val NOW = 1796546332961L // 2026-12-06 固定时钟，不依赖机器时间
    private val DAY = 86400000L

    private fun mkRow(id: String, ent: String, pred: String, value: String?, ts: Long, trust: Double, updated: Long): FactLogic.Row {
        val r = FactLogic.Row()
        r.id = id; r.ent = ent; r.pred = pred; r.value = value; r.ts = ts
        r.trust = trust; r.updated = updated; r.created = updated
        return r
    }

    private fun hasId(hits: List<Recall.Hit>, id: String): Boolean = hits.any { it.row.id == id }

    @Test
    fun vc233_L1_queryRewrite() {
        val q1 = Recall.parse("我妈生日是哪天", NOW)
        assertTrue(q1.ents.contains("妈妈"), "vc233A: 别名展开 我妈 → 妈妈")
        assertTrue(q1.terms.contains("生日"), "vc233B: 谓词词块 生日 保留")
        assertFalse(q1.terms.contains("哪天"), "vc233C: 问句词 哪天 不进词块")
        val q2 = Recall.parse("海康威视我持仓多少股", NOW)
        assertTrue(q2.ents.contains("海康"), "vc233D: 实体别名 海康威视 → 海康")
        assertTrue(q2.terms.contains("持仓股数"), "vc233E: 同义谓词 → 持仓股数")
        val q3 = Recall.parse("上个月买的基金", NOW)
        assertTrue(q3.hasWindow(), "vc233F: 相对时间 上个月 → 时间窗")
        assertTrue(q3.to > q3.from, "vc233G: 时间窗右端 > 左端")
        val q4 = Recall.parse("请问", NOW)
        assertTrue(q4.isEmpty(), "vc233H: 纯停用词 → 空改写（不硬查）")
        val q5 = Recall.parse("我的钱去哪了", NOW)
        assertFalse(q5.ents.contains("我"), "vc233I: 单字别名 我 不当实体")
    }

    @Test
    fun vc233_L3_scoring() {
        val rBirth = mkRow("f1", "妈妈", "生日", "三月十二", 0, 0.9, NOW - DAY * 30)
        val rPhone = mkRow("f2", "妈妈", "手机号", "13800000000", 0, 0.9, NOW - DAY * 30)
        val qa = Recall.parse("妈妈生日", NOW)
        val sAll = Recall.score(rBirth, qa, NOW)
        val sEntOnly = Recall.score(rPhone, qa, NOW)
        assertTrue(sAll > sEntOnly + 0.5, "vc233J: 全词 AND 明显高于仅实体命中")
        val rLo = mkRow("f3", "妈妈", "生日", "三月十二", 0, 0.2, NOW - DAY * 30)
        assertTrue(Recall.score(rBirth, qa, NOW) > Recall.score(rLo, qa, NOW), "vc233K: trust 高者分高")
        val rOld = mkRow("f4", "妈妈", "生日", "三月十二", 0, 0.9, NOW - DAY * 300)
        assertTrue(Recall.score(rBirth, qa, NOW) > Recall.score(rOld, qa, NOW), "vc233L: 越旧分越低")
        val qWin = Recall.parse("上个月基金", NOW)
        val rIn = mkRow("f5", "基金", "买入", "1000", qWin.from + DAY, 0.9, NOW - DAY * 3)
        val rOut = mkRow("f6", "基金", "买入", "1000", qWin.from - DAY * 40, 0.9, NOW - DAY * 3)
        assertTrue(Recall.score(rIn, qWin, NOW) > Recall.score(rOut, qWin, NOW), "vc233M: 时间窗内 > 窗外")
    }

    @Test
    fun vc233_L3_rank_redLineDedupLimit() {
        val qa = Recall.parse("妈妈生日", NOW)
        val rows = mutableListOf(
            mkRow("a1", "妈妈", "生日", "三月十二", 0, 0.9, NOW - DAY * 10)
        )
        val sup = mkRow("a2", "妈妈", "生日", "三月初三", 0, 0.9, NOW); sup.superseded = 1
        val pend = mkRow("a3", "妈妈", "生日", "五月五", 0, 0.9, NOW); pend.pending = 1
        val del = mkRow("a4", "妈妈", "生日", "六月六", 0, 0.9, NOW); del.deleted = 1
        rows.add(sup); rows.add(pend); rows.add(del)
        rows.add(mkRow("a5", "妈妈", "手机号", "139", 0, 0.5, NOW - DAY * 10))
        val hs = Recall.rank(rows, qa, NOW, 5)
        assertFalse(hasId(hs, "a2"), "vc233N: superseded 不注入")
        assertFalse(hasId(hs, "a3"), "vc233O: pending 不注入")
        assertFalse(hasId(hs, "a4"), "vc233P: 墓碑不注入")
        assertTrue(hs.size > 0 && hs[0].row.id == "a1", "vc233Q: top1 = 全词命中的 active 行")
        assertTrue(hs.size > 0 && hs[0].exact, "vc233R: 精确命中 exact=true")
        val hs1 = Recall.rank(rows, qa, NOW, 1)
        assertEquals(1, hs1.size, "vc233S: limit 生效（top1 只要 1 条）")
    }

    @Test
    fun vc233_L4_fallback() {
        val fb = mutableListOf(
            mkRow("b1", "今天", "天气", "晴", 0, 0.9, NOW - DAY * 2),
            mkRow("b2", "昨天", "天气", "雨", 0, 0.8, NOW - DAY * 3),
            mkRow("b3", "低信任", "备注", "x", 0, 0.3, NOW - DAY),
            mkRow("b4", "很久", "之前", "y", 0, 0.9, NOW - DAY * 30)
        )
        val f = Recall.fallback(fb, NOW, 2)
        assertEquals(2, f.size, "vc233T: L4 兜底最多 2 条")
        assertFalse(hasId(f, "b3"), "vc233U: 兜底排除 trust<0.6")
        assertFalse(hasId(f, "b4"), "vc233V: 兜底排除 7 天前")
        assertTrue(f.size > 0 && !f[0].exact, "vc233W: 兜底 exact=false（注入标 [可能]）")
    }

    @Test
    fun vc233_injectionLineMarkers() {
        val rBirth = mkRow("f1", "妈妈", "生日", "三月十二", 0, 0.9, NOW - DAY * 30)
        assertTrue(FactLogic.line(rBirth, "确").startsWith("- [确] "), "vc233X: 注入行 [确] 前缀")
        assertTrue(FactLogic.line(rBirth, "可能").startsWith("- [可能] "), "vc233Y: 注入行 [可能] 前缀")
        assertTrue(FactLogic.line(rBirth).startsWith("- [事实] "), "vc233Z: 记忆.md 渲染口径不变")
    }

    /* ---------- 回放集：200 实体 × 10 谓词 = 2000 条；100 query（70 调参 / 30 held-out） ---------- */

    /** java.util.Random(233001) 的逐位复刻（回放集 query 序列必须与旧实现一致）。 */
    private class JavaRandom(seedIn: Long) {
        private var seed: Long = (seedIn xor 0x5DEECE66DL) and ((1L shl 48) - 1)
        private fun next(bits: Int): Int {
            seed = (seed * 0x5DEECE66DL + 0xBL) and ((1L shl 48) - 1)
            return (seed ushr (48 - bits)).toInt()
        }
        fun nextInt(bound: Int): Int {
            var r = next(31)
            val m = bound - 1
            if ((bound and m) == 0) {
                r = ((bound.toLong() * r.toLong()) shr 31).toInt()
            } else {
                var u = r
                while (true) {
                    r = u % bound
                    if (u - r + m >= 0) break
                    u = next(31)
                }
            }
            return r
        }
    }

    @Test
    fun vc233_replaySet() {
        val fam = arrayOf(
            arrayOf("妈妈", "我妈"), arrayOf("老婆", "爱人"), arrayOf("海康", "海康威视"), arrayOf("宁德", "宁德时代"), arrayOf("平安", "中国平安"),
            arrayOf("神华", "中国神华"), arrayOf("格力", "格力电器"), arrayOf("阿里", "阿里巴巴"), arrayOf("腾讯", "腾讯控股"), arrayOf("招行", "招商银行")
        )
        val preds = arrayOf("生日", "持仓股数", "手机号", "居住地", "职业", "公司", "邮箱", "身高", "体重", "日期")
        val predSyn = arrayOf("过生日", "持仓", "电话", "住在", "职业", "单位", "email", "身高", "体重", "日期")
        val vals = arrayOf("三月十二", "500股", "13800001234", "杭州", "工程师", "海康", "ray@example.com", "175", "70", "2026-03-12")
        val pool = arrayOfNulls<FactLogic.Row>(2000)
        val entOf = arrayOfNulls<String>(200)
        var k = 0
        for (e in 0 until 200) {
            val ent = if (e < 10) fam[e][0] else if (e < 110) "同事A" + (e - 9) else "客户B" + (e - 109)
            entOf[e] = ent
            for (p in 0 until 10) {
                pool[k] = mkRow("r" + e + "_" + p, ent, preds[p], vals[p], 0, 0.6 + (p % 3) * 0.1,
                    NOW - DAY * ((30 + (e * 10 + p) % 300).toLong()))
                k++
            }
        }
        assertEquals(2000, pool.size, "vc233AA: 回放集事实 2000 条")
        val rnd = JavaRandom(233001L)
        val allPool = pool.filterNotNull()
        var r1 = 0; var r3 = 0
        for (i in 0 until 100) {
            val e = if (i < 40) rnd.nextInt(10) else 10 + rnd.nextInt(190)   // 前 40 必用别名族
            val p = rnd.nextInt(10)
            val query: String
            val style = i % 4
            query = if (i >= 98) {
                // 错字样本（已知不可救，按设计入集如实计失败）
                entOf[e] + "的" + if (style % 2 == 0) "生曰" else "生ㄖ"
            } else if (style == 0) {
                entOf[e] + "的" + preds[p] + "是什么"
            } else if (style == 1 && e < 10) {
                fam[e][1] + preds[p] + "是哪天"
            } else if (style == 2) {
                entOf[e] + predSyn[p]
            } else {
                entOf[e] + " " + vals[p].substring(0, minOf(2, vals[p].length))
            }
            val qq = Recall.parse(query, NOW)
            val hh = Recall.rank(allPool, qq, NOW, 3)
            val want = "r" + e + "_" + p
            val top1 = hh.size > 0 && want == hh[0].row.id
            val top3 = hasId(hh, want)
            if (top1) r1++
            if (top3) r3++
        }
        assertTrue(r3 >= 95, "vc233AB: 回放集 recall@3 ≥95%（实测 $r3%）")
        assertTrue(r1 >= 85, "vc233AC: 回放集 recall@1 ≥85%（实测 $r1%）")
    }

    @Test
    fun vc233_perf_10kRank() {
        val preds = arrayOf("生日", "持仓股数", "手机号", "居住地", "职业", "公司", "邮箱", "身高", "体重", "日期")
        val vals = arrayOf("三月十二", "500股", "13800001234", "杭州", "工程师", "海康", "ray@example.com", "175", "70", "2026-03-12")
        val big = mutableListOf<FactLogic.Row>()
        for (i in 0 until 10000) {
            big.add(mkRow("p$i", "实体" + (i % 500), preds[i % 10], vals[i % 10], 0, 0.7, NOW - DAY * (i % 400).toLong()))
        }
        val qp = Recall.parse("实体233 生日", NOW)
        val cost = LongArray(20)
        for (i in 0 until 20) {
            val t0 = System.nanoTime()
            Recall.rank(big, qp, NOW, 3)
            cost[i] = (System.nanoTime() - t0) / 1000000L
        }
        cost.sort()
        val p95 = cost[18]
        assertTrue(p95 <= 50, "vc233AD: 1 万条 p95 ≤50ms（实测 ${p95}ms）")
    }
}
