package com.pocketorca.bot.core.memo

import kotlin.math.max
import kotlin.math.min

/**
 * 事实层纯逻辑 —— 自旧 Java FactLogic（vc231→vc242）平移，行为等价。
 *
 * 记忆.md 行格式（可读 + 可逆）：
 *   `- [事实] 12-06 妈妈：生日 = 三月十二 (src:chat)`
 *   非条目行 → 原样保留、kind=note、标黄、不注入（绝不静默丢）。
 */
object FactLogic {

    const val SPLIT_ENT = "："
    const val SPLIT_EQ = " = "

    /* ---------------- 行数据 ---------------- */

    /** 一条事实（与 facts 表一一对应）。value 允许 null（老库行可能为空）。 */
    class Row {
        var id: String = ""
        var ent: String = ""
        var pred: String = ""
        var value: String? = ""
        var ts: Long = 0L
        var alias: String = ""
        var kind: String = "fact"
        var tags: String = ""
        var src: String = "user"
        var srcRef: String = ""
        var trust: Double = 0.5
        var superseded: Int = 0
        var pending: Int = 0
        var conflictOf: String = ""
        var created: Long = 0L
        var updated: Long = 0L
        var lastHit: Long = 0L
        var hits: Long = 0L
        var deleted: Int = 0
        var deletedAt: Long = 0L
        var until: Long = 0L // note 过期时间戳（0=不过期）
        var sensitivity: String = "local-only"
    }

    /** 记忆.md 解析结果。 */
    class Entry {
        var cat: String = "事实"
        var mmdd: String = ""
        var ent: String = ""
        var pred: String = ""
        var value: String = ""
        var src: String = "user"
        var raw: String = ""
        var ok: Boolean = false // false = 解析失败 → note
    }

    /** 保存计划里的一步。 */
    class Op private constructor(
        val kind: Int,
        val entry: Entry?,
        val old: Row?,
    ) {
        companion object {
            const val INSERT = 1
            const val REPLACE = 2 // 旧值 superseded + 新行插入
            const val TOUCH = 3 // 同键同值：只刷 trust/updated
            const val TOMBSTONE = 4 // 行被删 → 墓碑
            const val NOTE = 5 // 非条目行：原样保留

            internal fun of(kind: Int, entry: Entry?, old: Row?): Op = Op(kind, entry, old)
        }
    }

    /* ---------------- 类别 ↔ kind ---------------- */

    fun kindOf(cat: String?): String {
        if ("偏好" == cat || "pref" == cat) return "pref"
        if ("习惯" == cat || "habit" == cat) return "habit"
        if ("身份" == cat || "profile" == cat) return "profile"
        if ("备注" == cat || "note" == cat) return "note"
        return "fact"
    }

    fun catOf(kind: String?): String {
        if ("pref" == kind) return "偏好"
        if ("habit" == kind) return "习惯"
        if ("profile" == kind) return "身份"
        if ("note" == kind) return "备注"
        if ("episode" == kind) return "经历"
        return "事实"
    }

    /* ---------------- 渲染 ---------------- */

    fun line(r: Row?): String = line(r, "")

    /**
     * 事实行 → 注入行（mark=确/可能 时替换分类标签）。
     * src=llm 且 trust<0.7 的行一律标 [测]（未经用户确认的模型抽取行）。
     */
    fun line(r: Row?, mark: String?): String {
        if (r == null) return ""
        if ("episode" == r.kind) {
            // M1(1215)：情景行渲染 `- [经历] MM-dd 原句`（追加型，不带 ent/pred）
            val d = Norm.mmdd(if (r.ts > 0) r.ts else r.updated)
            val v = r.value ?: ""
            return if (d.isEmpty()) "- [经历] $v" else "- [经历] $d $v"
        }
        if ("note" == r.kind) {
            // P0-1(1214)：备忘行统一渲染 `- [备忘] MM-dd 原句`（ts=0 时用 updated；再无则不带日期）
            val d = Norm.mmdd(if (r.ts > 0) r.ts else r.updated)
            val v = r.value ?: ""
            return if (d.isEmpty()) "- [备忘] $v" else "- [备忘] $d $v"
        }
        var tag = if (mark.isNullOrEmpty()) catOf(r.kind) else mark
        if ("llm" == r.src && r.trust < 0.7) tag = "测"
        val d = Norm.mmdd(r.ts)
        val sb = StringBuilder()
        sb.append("- [").append(tag).append("] ")
        if (d.isNotEmpty()) sb.append(d).append(' ')
        sb.append(r.ent).append(SPLIT_ENT).append(r.pred).append(SPLIT_EQ).append(r.value ?: "null")
        if (r.src.isNotEmpty()) sb.append(" (src:").append(r.src).append(')')
        return sb.toString()
    }

    /** 行列表 → 记忆.md 全文（结尾一个换行；空列表 = 空文件）。 */
    fun render(rows: List<Row>?): String {
        val sb = StringBuilder()
        if (rows != null) {
            for (r in rows) {
                if (r == null) continue
                if ("note" == r.kind && (r.value == null || r.value!!.jtrim().isEmpty())) continue
                val l = line(r)
                if (l.jtrim().isEmpty()) continue
                sb.append(l).append('\n')
            }
        }
        return sb.toString()
    }

    /* ---------------- vc242（生命周期）：resident 打分 + 衰减判据 ---------------- */

    /**
     * 常驻事实选取分：0.5×trust + 0.3×min(hits,10)/10 + 0.2×recency；recency = max(0, 1−ageDays/30)。
     * ageDays 按 updated（0 则 created；再 0 视为最新）。
     */
    fun residentScore(trust: Double, hits: Long, updated: Long, created: Long, nowMs: Long): Double {
        val base = if (updated > 0) updated else created
        val ageDays = if (base <= 0) 0.0 else max(0.0, (nowMs - base) / 86400000.0)
        val recency = max(0.0, 1.0 - ageDays / 30.0)
        val h = min(max(hits, 0L), 10L) / 10.0
        return 0.5 * max(0.0, min(trust, 1.0)) + 0.3 * h + 0.2 * recency
    }

    /**
     * 自动衰减判据：active 且 trust≤0.65 且 hits=0 且 60 天未 updated → 该归档。
     * 60 天整（含）即命中。
     */
    fun decayDue(trust: Double, hits: Long, updated: Long, nowMs: Long): Boolean {
        if (trust > 0.65) return false
        if (hits > 0) return false
        if (updated <= 0) return false
        return nowMs - updated >= 60L * 86400000L
    }

    /* ---------------- 解析 ---------------- */

    /** 解析一行（单行，非多行）。 */
    fun parse(rawLine: String?): Entry {
        val e = Entry()
        e.raw = rawLine ?: ""
        var l = e.raw.jtrim()
        if (!l.startsWith("- [")) {
            e.ok = false
            return e
        }
        val rb = l.indexOf(']')
        if (rb < 0) {
            e.ok = false
            return e
        }
        e.cat = l.substring(3, rb).jtrim()
        var rest = l.substring(rb + 1).jtrim()
        // MM-dd（可选）
        if (rest.length >= 6 && rest[2] == '-' && isDig(rest[0]) && isDig(rest[1]) &&
            isDig(rest[3]) && isDig(rest[4]) && rest[5] == ' '
        ) {
            e.mmdd = rest.substring(0, 5)
            rest = rest.substring(6).jtrim()
        }
        // (src:xxx) 标记：可能在行尾，也可能被用户在标记后追加了文字。
        val si = rest.lastIndexOf("(src:")
        if (si >= 0) {
            val close = rest.indexOf(')', si + 5)
            if (close > si) {
                e.src = rest.substring(si + 5, close).jtrim()
                val before = rest.substring(0, si).jtrim()
                val after = rest.substring(close + 1).jtrim()
                rest = if (after.isEmpty()) before else "$before $after".jtrim()
            }
        }
        var ci = rest.indexOf(SPLIT_ENT)
        // 兼容 ASCII 冒号（老数据/用户手打常见 `我: 生日 = 三月十二`）
        var sepLen = SPLIT_ENT.length
        if (ci <= 0) {
            ci = rest.indexOf(':')
            sepLen = 1
        }
        if (ci <= 0) {
            e.ok = false
            return e
        }
        e.ent = rest.substring(0, ci).jtrim()
        val body = rest.substring(ci + sepLen).jtrim()
        val ei = body.indexOf(SPLIT_EQ)
        if (ei <= 0) {
            e.ok = false
            return e
        }
        e.pred = body.substring(0, ei).jtrim()
        e.value = body.substring(ei + SPLIT_EQ.length).jtrim()
        e.ok = e.ent.isNotEmpty() && e.pred.isNotEmpty() && e.value.isNotEmpty()
        return e
    }

    /** 多行文本 → 条目/备注序列（空行忽略，其它行原样进 EXTRA）。 */
    fun parseAll(md: String?): List<Entry> {
        val out = ArrayList<Entry>()
        if (md == null) return out
        for (raw in javaSplitLines(md, keepTrailing = true)) {
            if (raw.jtrim().isEmpty()) continue
            out.add(parse(raw))
        }
        return out
    }

    /* ---------------- 同键判定 ---------------- */

    const val SAME = "same"
    const val REPLACE = "replace"
    const val CONFLICT = "conflict"

    /**
     * 同 (ent,pred) 两条值的处理方式：
     * 归一后相同 → same；不同 → replace；不同且来自导入 → conflict。
     */
    fun decide(oldVal: String?, newVal: String?, src: String?): String {
        val a = Norm.text(oldVal)
        val b = Norm.text(newVal)
        if (a == b) return SAME
        if ("import" == src) return CONFLICT
        return REPLACE
    }

    /* ---------------- 保存计划（记忆.md → facts） ---------------- */

    fun plan(current: List<Row>?, newMd: String?, nowMs: Long): List<Op> {
        val ops = ArrayList<Op>()
        val entries = parseAll(newMd)
        val seen = HashSet<String>()
        val noteRaws = HashSet<String>()
        val actives = ArrayList<Row>()
        if (current != null) {
            for (r in current) {
                if (r == null || r.deleted != 0 || r.superseded != 0 || r.pending != 0) continue
                if ("note" == r.kind) {
                    noteRaws.add((r.value ?: "").jtrim())
                    continue
                }
                if ("episode" == r.kind) continue // M1：情景层只存库不落 记忆.md，不参与 md 对账
                actives.add(r)
            }
        }
        for (e in entries) {
            if (!e.ok) {
                ops.add(Op.of(Op.NOTE, e, null))
                continue
            }
            val ent = Norm.entity(e.ent)
            val pred = Norm.predicate(e.pred)
            val value = Norm.text(e.value)
            e.ent = ent
            e.pred = pred
            e.value = value
            val key = ent + "\u0001" + pred
            seen.add(key)
            var hit: Row? = null
            for (r in actives) {
                if (r.ent == ent && r.pred == pred) {
                    hit = r
                    break
                }
            }
            if (hit == null) {
                ops.add(Op.of(Op.INSERT, e, null))
            } else if (Norm.text(hit.value) == value) {
                ops.add(Op.of(Op.TOUCH, e, hit))
            } else {
                ops.add(Op.of(Op.REPLACE, e, hit))
            }
        }
        for (r in actives) {
            if (!seen.contains(r.ent + "\u0001" + r.pred)) ops.add(Op.of(Op.TOMBSTONE, null, r))
        }
        return ops
    }

    /** 计划摘要：新增/覆盖/未变/删除/备注。 */
    fun planSummary(ops: List<Op>?): String {
        var i0 = 0
        var r0 = 0
        var t0 = 0
        var d0 = 0
        var n0 = 0
        if (ops != null) {
            for (op in ops) {
                when (op.kind) {
                    Op.INSERT -> i0++
                    Op.REPLACE -> r0++
                    Op.TOUCH -> t0++
                    Op.TOMBSTONE -> d0++
                    Op.NOTE -> n0++
                }
            }
        }
        return "新增 $i0 · 覆盖 $r0 · 未变 $t0 · 删除 $d0 · 备注 $n0"
    }

    /* ---------------- UUID v7 ---------------- */

    /** 手写 UUID v7：48 位毫秒时间戳 + 版本/随机位（不引依赖）。 */
    fun uuidV7(ms: Long, randA: Long, randB: Long): String {
        val b = ByteArray(16)
        var t = ms
        for (i in 5 downTo 0) {
            b[i] = (t and 0xFF).toByte()
            t = t ushr 8
        }
        var a = randA
        for (i in 6..7) {
            b[i] = (a and 0xFF).toByte()
            a = a ushr 8
        }
        b[6] = ((b[6].toInt() and 0x0F) or 0x70).toByte() // version 7
        var c = randB
        for (i in 15 downTo 8) {
            b[i] = (c and 0xFF).toByte()
            c = c ushr 8
        }
        b[8] = ((b[8].toInt() and 0x3F) or 0x80).toByte() // variant
        val sb = StringBuilder(36)
        for (i in 0 until 16) {
            if (i == 4 || i == 6 || i == 8 || i == 10) sb.append('-')
            sb.append(HEX[(b[i].toInt() ushr 4) and 0xF]).append(HEX[b[i].toInt() and 0xF])
        }
        return sb.toString()
    }

    /** 旧条目行（`- [类别] ...`）取类别；取不到返回「事实」。 */
    fun catOfLine(line: String?): String {
        if (line == null) return "事实"
        val a = line.indexOf('[')
        val b = line.indexOf(']', a)
        if (a < 0 || b <= a) return "事实"
        val c = line.substring(a + 1, b).jtrim()
        return if (c.isEmpty()) "事实" else c
    }

    private fun isDig(c: Char): Boolean = c in '0'..'9'

    private const val HEX = "0123456789abcdef"
}
