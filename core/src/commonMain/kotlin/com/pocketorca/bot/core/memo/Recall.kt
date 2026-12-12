package com.pocketorca.bot.core.memo

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * vc233（WP2）：召回管线 L1–L4 —— 查询改写、多路命中、合并打分、无命中兜底。
 * 自旧 Java Recall.java 平移，行为等价（纯函数、零平台依赖，io/DB 在 FactStore 内）。
 * 打分口径（BRIEF §4 WP2）：
 *   路 A 全词 AND   +2.0
 *   路 B 实体命中   +1.2
 *   路 C 任一 OR    +0.3 × 命中词数
 *   路 D 标签命中   +0.6
 *   合并            +0.3 × trust − 0.5 × ln(1 + age_days/30)
 * 时间窗命中的事实额外 +0.8（相对时间查询只有一条 active，靠它排前）。
 *
 * 红线：superseded / pending / deleted 永远不进结果（调用方传 active 行，这里再兜一层）。
 */
object Recall {

    private val TIME_WORDS = arrayOf(
        "大后天", "上个月", "下个月", "这个月", "上星期", "下星期", "这星期",
        "今天", "今日", "昨天", "昨日", "前天", "明天", "明日", "后天",
        "上周", "本周", "这周", "下周", "上月", "本月", "下月",
        "去年", "今年", "明年"
    )

    /** 查询里必删的停用词（长词在前，避免「我的」被「我」先吃掉）。 */
    private val STOP = arrayOf(
        "是不是", "请问", "帮我", "一下", "什么", "怎么", "多少", "几个", "记得", "上次", "之前",
        "我的", "你的", "他的", "她的", "我家", "你家", "还有", "以及", "那个", "这个",
        "哪天", "几号", "是什么", "叫什么", "干什么", "住在哪", "住哪",
        "的", "了", "吗", "呢", "吧", "啊", "呀", "是", "有", "在", "和", "与",
        "我", "你", "他", "她", "它", "这", "那", "就", "都", "也", "还", "要", "会", "能", "哪", "几", "谁"
    )

    /** L1 改写后的查询。 */
    class Q(raw: String?) {
        val raw: String = Norm.text(raw)
        val terms = mutableListOf<String>()   // 规范实体 + 谓词 + 剩余词块
        val ents = mutableListOf<String>()    // 展开后的规范实体
        var from: Long = 0L   // 相对时间窗（含），0=无
        var to: Long = 0L     // 相对时间窗（含）

        fun hasWindow(): Boolean = from > 0 && to >= from
        fun isEmpty(): Boolean = terms.isEmpty()
    }

    /** 单条命中。exact=false 只出现在 L4 兜底（标 [可能]）。 */
    class Hit(val row: FactLogic.Row, val score: Double, val exact: Boolean)

    /* ---------------- L1 查询改写 ---------------- */

    /**
     * 查询改写：别名展开 → 谓词归一 → 时间窗展开 → 停用词剥离 → 剩余词块。
     * 只做确定性改写，不做同义词猜译（猜错比查不到更坏）。
     */
    fun parse(
        query: String?,
        nowMs: Long,
        tz: TimeZone = TimeZone.currentSystemDefault(),
    ): Q {
        val q = Q(query)
        var rest = q.raw
        if (rest.isEmpty()) return q

        // 1) 实体别名：最长优先，命中后从剩余文本里挖掉（避免「我妈」被当成两个词块）
        rest = expandEntities(rest, q)

        // 2) 谓词同义：同样最长优先
        rest = expandPreds(rest, q)

        // 3) 相对时间：识别词并定窗；对应词也从剩余文本挖掉
        for (w in TIME_WORDS) {
            if (rest.contains(w)) {
                val t = Norm.isoToMs(Norm.date(w, nowMs, tz), tz)
                if (t > 0) {
                    q.from = windowStart(w, t, tz)
                    q.to = windowEnd(w, t, tz)
                }
                rest = rest.replace(w, " ")
                break
            }
        }
        // 「X月Y日/X号」这类具体日期也给一个 ±0 的窗（值命中优先）
        if (!q.hasWindow()) {
            val cn = Norm.cnMonthDay(rest, year(nowMs, tz))
            if (cn.isNotEmpty()) {
                val t = Norm.isoToMs(cn, tz)
                if (t > 0) { q.from = t; q.to = t + 86400000L - 1 }
            }
        }

        // 4) 停用词剥离
        for (s in STOP) rest = rest.replace(s, " ")

        // 5) 剩余文本切词块（按非字母数字/汉字边界），去重、去 1 字噪声、上限 8
        val parts = rest.split(Regex("[^0-9A-Za-z\\u4e00-\\u9fa5]+"))
        val seen = mutableSetOf<String>()
        for (p in parts) {
            if (q.terms.size >= 8) break
            val t = Norm.text(p)
            if (t.length < 2) continue
            if (!seen.add(t)) continue
            q.terms.add(t)
        }
        return q
    }

    private fun expandEntities(rest0: String, q: Q): String {
        var s = rest0
        var progressed = true
        while (progressed) {
            progressed = false
            var bestKey = ""
            var bestCanon = ""
            for (i in 0 until Norm.entCount) {
                val k = Norm.entKey(i)
                val canon = Norm.entValue(i)
                if (k.length < 2) continue               // 单字别名（我/娘）不参与改写，噪声太大
                if (k.length <= bestKey.length) continue
                if (!s.contains(k)) continue
                bestKey = k
                bestCanon = canon
            }
            if (bestKey.isNotEmpty()) {
                if (!q.ents.contains(bestCanon) && q.ents.size < 4) {
                    q.ents.add(bestCanon)
                    if (!q.terms.contains(bestCanon) && q.terms.size < 8) q.terms.add(bestCanon)
                }
                s = s.replace(bestKey, " ")
                progressed = true
            }
        }
        return s
    }

    private fun expandPreds(rest0: String, q: Q): String {
        var s = rest0
        var progressed = true
        while (progressed) {
            progressed = false
            var bestKey = ""
            var bestCanon = ""
            for (i in 0 until Norm.predCount) {
                val k = Norm.predKey(i)
                val canon = Norm.predValue(i)
                if (k.length < 2) continue
                if (isQuestionWord(k)) continue   // 「哪天/几号」是问句词，不是用户断言的事实
                if (k.length <= bestKey.length) continue
                if (!s.contains(k)) continue
                bestKey = k
                bestCanon = canon
            }
            if (bestKey.isNotEmpty()) {
                if (!q.terms.contains(bestCanon) && q.terms.size < 8) q.terms.add(bestCanon)
                s = s.replace(bestKey, " ")
                progressed = true
            }
        }
        return s
    }

    /** 纯问句词：不当作谓词改写（它们的规范谓词是与否无关的类别名）。 */
    fun isQuestionWord(k: String): Boolean =
        k == "哪天" || k == "几号" || k == "叫什么" || k == "干什么的" || k == "住哪" || k == "多少"

    /** 「上个月」→ 上月 1 日；「上周」→ 7 天前 0 点；日粒度词 → 当天 0 点。 */
    fun windowStart(w: String, t: Long, tz: TimeZone = TimeZone.currentSystemDefault()): Long {
        val d = kotlinx.datetime.Instant.fromEpochMilliseconds(t).toLocalDateTime(tz).date
        if (w.contains('月') && (w.startsWith("上") || w.startsWith("这") || w.startsWith("本") || w.startsWith("下"))) {
            return LocalDate(d.year, d.monthNumber, 1).atStartOfDayIn(tz).toEpochMilliseconds()
        }
        val dd = if (w.startsWith("上") && (w.contains('周') || w.contains("星期"))) {
            // 上周 = 7 天前那天起算 7 天
            LocalDate.fromEpochDays(d.toEpochDays() - 7)
        } else d
        return dd.atStartOfDayIn(tz).toEpochMilliseconds()
    }

    fun windowEnd(w: String, t: Long, tz: TimeZone = TimeZone.currentSystemDefault()): Long {
        val start = windowStart(w, t, tz)
        val d = kotlinx.datetime.Instant.fromEpochMilliseconds(start).toLocalDateTime(tz).date
        val end = when {
            w.contains('月') && (w.startsWith("上") || w.startsWith("这") || w.startsWith("本") || w.startsWith("下")) ->
                d.plus(1, DateTimeUnit.MONTH)
            w.startsWith("上") && (w.contains('周') || w.contains("星期")) ->
                d.plus(7, DateTimeUnit.DAY)
            w.contains('年') ->
                d.plus(1, DateTimeUnit.YEAR)
            else ->
                d.plus(1, DateTimeUnit.DAY)
        }
        return end.atStartOfDayIn(tz).toEpochMilliseconds() - 1
    }

    private fun year(nowMs: Long, tz: TimeZone): Int =
        kotlinx.datetime.Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(tz).year

    /* ---------------- L2/L3 命中与打分（纯函数） ---------------- */

    /** 事实是否命中某个词（ent/pred/val/alias/tags 五路）。 */
    fun match(r: FactLogic.Row?, term: String?): Boolean {
        if (r == null || term == null || term.isEmpty()) return false
        return has(r.ent, term) || has(r.pred, term) || has(r.value, term) ||
            has(r.alias, term) || has(r.tags, term)
    }

    private fun has(s: String?, term: String): Boolean =
        s != null && s.isNotEmpty() && s.contains(term)

    fun matchedTerms(r: FactLogic.Row, q: Q): Int {
        var n = 0
        for (t in q.terms) if (match(r, t)) n++
        return n
    }

    fun entHit(r: FactLogic.Row, q: Q): Boolean {
        for (e in q.ents) if (e == r.ent) return true
        return false
    }

    fun tagHit(r: FactLogic.Row, q: Q): Boolean {
        if (r.tags.isEmpty()) return false
        for (t in q.terms) if (r.tags.contains(t)) return true
        return false
    }

    /** 单条打分（纯函数，口径见类注释）。 */
    fun score(r: FactLogic.Row?, q: Q?, nowMs: Long): Double {
        if (r == null || q == null || q.isEmpty()) return 0.0
        val n = matchedTerms(r, q)
        val eh = entHit(r, q)
        val all = n == q.terms.size && q.terms.isNotEmpty()
        var s = 0.0
        if (all) s += 2.0                 // 路 A
        if (eh) s += 1.2                  // 路 B
        s += 0.3 * n                      // 路 C
        // 实体精确相等加成：防「客户B7」被「客户B71」的前缀命中抢走（前缀子串在 0.3 档拿不到分）
        for (t in q.terms) {
            if (t == r.ent) { s += 1.0; break }
        }
        if (tagHit(r, q)) s += 0.6        // 路 D
        val base = if (r.updated > 0) r.updated else r.created
        val ageDays = if (base <= 0) 0.0 else max(0.0, (nowMs - base) / 86400000.0)
        s += 0.3 * r.trust
        s -= 0.5 * ln(1.0 + ageDays / 30.0)
        if (q.hasWindow() && r.ts > 0) {
            if (r.ts >= q.from && r.ts <= q.to) s += 0.8
            else s -= 0.3
        }
        return s
    }

    /** active 行过滤（红线：superseded/pending/deleted 永不进结果）。 */
    fun live(r: FactLogic.Row?): Boolean =
        r != null && r.superseded == 0 && r.pending == 0 && r.deleted == 0

    /**
     * L3 合并排序：过滤非 active → 打分 → 同 (ent,pred) 只留分最高 → 取 top limit。
     * 返回空表示「没有直接命中」，调用方走 L4。
     */
    fun rank(rows: List<FactLogic.Row>?, q: Q?, nowMs: Long, limit: Int): List<Hit> {
        val out = mutableListOf<Hit>()
        if (rows == null || q == null || q.isEmpty()) return out
        val lim = if (limit <= 0) 5 else min(limit, 20)
        val cands = mutableListOf<FactLogic.Row>()
        for (r in rows) {
            if (!live(r)) continue
            if (matchedTerms(r, q) == 0) continue   // 一条词都没中 → 不算命中
            cands.add(r)
        }
        for (r in cands) {
            val s = score(r, q, nowMs)
            if (s <= 0.05) continue
            // 同 (ent,pred) 只留最高分（唯一索引保证正常情况只有一行，这里防脏数据）
            var dup = false
            for (j in out.indices) {
                val h = out[j]
                if (h.row.ent == r.ent && h.row.pred == r.pred) {
                    dup = true
                    if (s > h.score) out[j] = Hit(r, s, true)
                    break
                }
            }
            if (!dup) out.add(Hit(r, s, true))
        }
        sortHits(out)
        while (out.size > lim) out.removeAt(out.size - 1)
        return out
    }

    /**
     * L4 兜底：近 7 天、trust≥0.6 的活跃事实，最多 max 条，标 [可能]。
     * 用于「问的东西库里没有」时避免完全想不起的观感。
     */
    fun fallback(rows: List<FactLogic.Row>?, nowMs: Long, max: Int): List<Hit> {
        val cands = mutableListOf<FactLogic.Row>()
        val week = 7L * 86400000L
        if (rows != null) {
            for (r in rows) {
                if (!live(r)) continue
                if (r.trust < 0.6) continue
                val base = if (r.updated > 0) r.updated else r.created
                if (base <= 0 || nowMs - base > week) continue
                cands.add(r)
            }
        }
        val out = mutableListOf<Hit>()
        for (r in cands) out.add(Hit(r, score(r, newQ(r.ent), nowMs), false))
        sortHits(out)
        val lim = if (max <= 0) 2 else min(max, 5)
        while (out.size > lim) out.removeAt(out.size - 1)
        return out
    }

    private fun newQ(ent: String?): Q {
        val q = Q(ent ?: "")
        if (!ent.isNullOrEmpty()) { q.terms.add(ent); q.ents.add(ent) }
        return q
    }

    /** 分数降序 → updated 降序 → id 升序（稳定）。 */
    fun sortHits(hits: MutableList<Hit>) {
        for (i in 1 until hits.size) {
            val key = hits[i]
            var j = i - 1
            while (j >= 0 && less(hits[j], key)) {
                hits[j + 1] = hits[j]
                j--
            }
            hits[j + 1] = key
        }
    }

    private fun less(a: Hit, b: Hit): Boolean {
        if (a.score != b.score) return a.score < b.score
        if (a.row.updated != b.row.updated) return a.row.updated < b.row.updated
        return a.row.id > b.row.id
    }
}
