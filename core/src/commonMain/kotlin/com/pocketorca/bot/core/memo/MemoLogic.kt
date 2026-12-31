package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 记忆便签纯函数内核 —— 自旧 Java MemoLogic（vc227→vc242）平移，行为等价。
 *
 * 口径：
 * - 条目格式：`- [类别] MM-dd #标签 原句 (src:chat|user)`，长度 ≤80 字；
 * - 注入顺序：today → 设定(soul) → 用户(user) → 常驻(resident) → 命中行；
 * - 命中算法：CJK 相邻二元组倒排，不跨标点；≤5 行；零命中不加任何废话；
 * - 版本号：只跟稳定区走（由调用方传入），内容不变版本号不动；
 * - 总预算 ≤800 tok：soul 不可截，先砍命中行，再截 user。
 *
 * token 口径：中文 0.7 tok/字 + ASCII/3.5 tok/字符（与旧实现同构）。
 * 注意：Java 的 String.trim()/split() 语义与 Kotlin 默认不同，这里统一走 [jtrim]/[javaSplitLines]。
 */
object MemoLogic {

    const val BUDGET_TOKENS = 800
    const val MAX_HITS = 5
    const val MAX_ENTRY_CHARS = 80

    /** 命中行预算上限（≤200 tok）。 */
    const val HITS_TOKENS = 200

    /** 常驻事实段预算（tok，vc85 120→240）。 */
    const val RESIDENT_TOKENS = 240

    const val MARK_OPEN = "<memo v="
    const val MARK_CLOSE = "</memo>"

    /** vc21：App 层注入块的正文前缀（原文块/写入回执），检索时不算「用户的问题」。 */
    const val INJECT_HEAD = "【系统注入·"

    /* ---------------- token 估算 ---------------- */

    fun isCjk(c: Char): Boolean =
        (c in '\u4E00'..'\u9FFF') || (c in '\u3400'..'\u4DBF')

    /** 中文 0.7 tok/字 + ASCII 3.5 字符/tok，向上取整。 */
    fun estTokens(s: String?): Int {
        if (s.isNullOrEmpty()) return 0
        var cjk = 0
        var other = 0
        for (c in s) {
            if (isCjk(c)) cjk++ else other++
        }
        return ceil(cjk * 0.7 + other / 3.5).toInt()
    }

    /** 按 token 预算二分截断（字符级，不依赖 tokenizer）。 */
    fun clipTokens(s: String?, maxTok: Int): String {
        if (s == null) return ""
        if (maxTok <= 0) return ""
        if (estTokens(s) <= maxTok) return s
        var lo = 0
        var hi = s.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (estTokens(s.substring(0, mid)) <= maxTok) lo = mid else hi = mid - 1
        }
        return s.substring(0, lo)
    }

    /* ---------------- 文本与条目 ---------------- */

    /** 去换行、压缩空白（条目必须单行）。 */
    fun norm(s: String?): String {
        if (s == null) return ""
        val sb = StringBuilder()
        var space = false
        for (c in s) {
            if (c == '\n' || c == '\r' || c == '\t' || c == ' ') {
                space = sb.isNotEmpty()
                continue
            }
            if (space) {
                sb.append(' ')
                space = false
            }
            sb.append(c)
        }
        return sb.toString().jtrim()
    }

    fun clipChars(s: String?, max: Int): String {
        if (s == null) return ""
        return if (s.length <= max) s else s.substring(0, max)
    }

    /** 单条记忆行：`- [类别] MM-dd 原句 (src:chat)`。 */
    fun formatEntry(cat: String?, mmdd: String?, text: String?, src: String?): String {
        val c = if (cat.isNullOrEmpty()) "事实" else cat
        val d = mmdd ?: ""
        val t = clipChars(norm(text), MAX_ENTRY_CHARS)
        val s = if (src.isNullOrEmpty()) "chat" else src
        return "- [$c] $d $t (src:$s)"
    }

    /** 从 memory.md 抽条目行（以 "- [" 开头），保持原顺序。 */
    fun entryLines(md: String?): List<String> {
        val out = ArrayList<String>()
        if (md == null) return out
        for (raw in javaSplitLines(md, keepTrailing = false)) {
            val l = raw.jtrim()
            if (l.startsWith("- [")) out.add(l)
        }
        return out
    }

    /* ---------------- 命中算法（CJK 二元组） ---------------- */

    /** CJK 二元组；遇到非中文即断开（不跨标点/空格）。 */
    fun bigrams(s: String?): List<String> {
        val out = ArrayList<String>()
        if (s == null) return out
        var prev: String? = null
        for (c in s) {
            if (!isCjk(c)) {
                prev = null
                continue
            }
            val cur = c.toString()
            if (prev != null) out.add(prev + cur)
            prev = cur
        }
        return out
    }

    /** 一条记忆行与查询的二元组重合数（去重计分）。 */
    fun hitScore(query: String?, line: String?): Int {
        val qb = bigrams(query)
        if (qb.isEmpty() || line == null) return 0
        val q = HashSet(qb)
        val seen = HashSet<String>()
        var score = 0
        for (b in bigrams(line)) {
            if (b in q && seen.add(b)) score++
        }
        return score
    }

    /** 按分数降序取前 max 条（同分保持文件顺序，稳定）。 */
    fun rankHits(query: String?, lines: List<String>?, max: Int): List<String> {
        val out = ArrayList<String>()
        if (lines.isNullOrEmpty() || max <= 0) return out
        if (query == null || query.jtrim().isEmpty()) return out
        val n = lines.size
        val score = IntArray(n)
        val order = IntArray(n)
        for (i in 0 until n) {
            score[i] = hitScore(query, lines[i])
            order[i] = i
        }
        // 插入排序：分数降序、同分按原序（与旧实现一致的稳定序）
        for (i in 1 until n) {
            val idx = order[i]
            val sc = score[idx]
            var j = i - 1
            while (j >= 0 && score[order[j]] < sc) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = idx
        }
        var i = 0
        while (i < n && out.size < max) {
            val idx = order[i]
            if (score[idx] <= 0) break
            out.add(lines[idx])
            i++
        }
        return out
    }

    /* ---------------- 注入块 ---------------- */

    /** 组装结果。 */
    class Block(
        val text: String,
        val tokens: Int,
        val hits: Int,
        val truncated: Boolean,
        /** soul 单独就超预算 → 放弃注入（显式失败，不静默塞半截）。 */
        val skipped: Boolean,
    ) {
        override fun toString(): String =
            JObj().put("text", text).put("tokens", tokens).put("hits", hits)
                .put("truncated", truncated).put("skipped", skipped).toString()
    }

    /** 组装注入块（旧 3 参兼容：无 today）。 */
    fun build(soul: String?, user: String?, hits: List<String>?, version: Int): Block =
        build(soul, user, hits, version, null)

    /** 组装注入块（vc234：带 [今天]）。 */
    fun build(soul: String?, user: String?, hits: List<String>?, version: Int, todayLine: String?): Block =
        build(soul, user, null, hits, version, todayLine)

    /** 组装注入块（vc236：含 [常驻]）。稳定区在前，命中行在尾——命中行变化不影响 KV 前缀。
     *  soul 不可截；超预算先砍命中行，再截 user。
     *  P0-1(1214)：notes = 备忘行（kind=note），[备忘] 段位于 [常驻] 之后、命中行之前，与常驻共享 RESIDENT_TOKENS。 */
    fun build(
        soul: String?,
        user: String?,
        resident: List<String>?,
        hits: List<String>?,
        version: Int,
        todayLine: String?,
        notes: List<String>? = null,
        episodes: List<String>? = null,
    ): Block {
        val s = soul?.jtrim() ?: ""
        val u = user?.jtrim() ?: ""
        val h = ArrayList<String>()
        if (hits != null) {
            var i = 0
            while (i < hits.size && h.size < MAX_HITS) {
                val line = hits[i]
                if (line != null && line.jtrim().isNotEmpty()) h.add(line.jtrim())
                i++
            }
        }
        var truncated = false
        val open = "$MARK_OPEN$version>\n"
        val close = "\n$MARK_CLOSE"
        val wrapper = estTokens(open + close) + 8

        // soul 不可截：它自己就超预算时放弃本次注入（红线：失败必须报失败）
        if (estTokens(s) + wrapper + 24 > BUDGET_TOKENS) {
            return Block("", 0, 0, true, true)
        }
        val sb = StringBuilder()
        sb.append(open)
        var used = wrapper
        // 块头固定行 [今天] YYYY-MM-DD（模型无当前日期）
        val tl = todayLine?.jtrim() ?: ""
        if (tl.isNotEmpty()) {
            sb.append(tl).append('\n')
            used += estTokens(tl) + 1
        }
        if (s.isNotEmpty()) {
            sb.append("[设定]\n").append(s).append('\n')
            used += estTokens("[设定]\n") + estTokens(s) + 1
        }
        val remain = BUDGET_TOKENS - used
        var uu = u
        if (uu.isNotEmpty() && estTokens(uu) > remain - 8) {
            uu = clipTokens(uu, max(0, remain - 8))
            truncated = true
        }
        if (uu.isNotEmpty()) {
            sb.append("[用户]\n").append(uu).append('\n')
            used += estTokens("[用户]\n") + estTokens(uu) + 1
        }
        // [常驻] 段（不依赖查询），预算 ≤ RESIDENT_TOKENS
        var resKept = 0
        if (!resident.isNullOrEmpty()) {
            val rb = min(RESIDENT_TOKENS, max(0, BUDGET_TOKENS - used - 24))
            var ru = 0
            val rs = StringBuilder()
            for (line0 in resident) {
                if (line0 == null || line0.jtrim().isEmpty()) continue
                val line = line0.jtrim()
                val t = estTokens(line) + 1
                if (ru + t > rb) {
                    truncated = true
                    break
                }
                rs.append(line).append('\n')
                ru += t
                resKept++
            }
            if (resKept > 0) {
                sb.append("[常驻]\n").append(rs)
                used += estTokens("[常驻]\n") + ru
            }
        }
        // [备忘] 段（P0-1）：无结构事实容器，位于 [常驻] 之后；与 [常驻] 共享 RESIDENT_TOKENS 预算，最多 4 条
        if (!notes.isNullOrEmpty()) {
            val nb = min(RESIDENT_TOKENS, max(0, BUDGET_TOKENS - used - 24))
            var nu = 0
            var nKept = 0
            val ns = StringBuilder()
            for (line0 in notes) {
                if (nKept >= 4) break
                if (line0 == null || line0.jtrim().isEmpty()) continue
                val line = line0.jtrim()
                val t = estTokens(line) + 1
                if (nu + t > nb) {
                    truncated = true
                    break
                }
                ns.append(line).append('\n')
                nu += t
                nKept++
            }
            if (nKept > 0) {
                sb.append("[备忘]\n").append(ns)
                used += estTokens("[备忘]\n") + nu
            }
        }
        // [经历] 段（M1）：情景层（带日期标注），位于 [备忘] 之后；与 [常驻] 共享 RESIDENT_TOKENS 预算，最多 4 条
        if (!episodes.isNullOrEmpty()) {
            val eb = min(RESIDENT_TOKENS, max(0, BUDGET_TOKENS - used - 24))
            var eu = 0
            var eKept = 0
            val es = StringBuilder()
            for (line0 in episodes) {
                if (eKept >= 4) break
                if (line0 == null || line0.jtrim().isEmpty()) continue
                val line = line0.jtrim()
                val t = estTokens(line) + 1
                if (eu + t > eb) {
                    truncated = true
                    break
                }
                es.append(line).append('\n')
                eu += t
                eKept++
            }
            if (eKept > 0) {
                sb.append("[经历]\n").append(es)
                used += estTokens("[经历]\n") + eu
            }
        }
        // 命中行：最多 MAX_HITS 条、总 HITS_TOKENS tok（超出就少放，并把该行截断）
        val kept = ArrayList<String>()
        val hitBudget = min(HITS_TOKENS, max(0, BUDGET_TOKENS - used - 16))
        var hitUsed = 0
        for (line in h) {
            val t = estTokens(line) + 1
            if (hitUsed + t > hitBudget) {
                val room = hitBudget - hitUsed - 1
                if (room > 8) {
                    kept.add(clipTokens(line, room))
                    hitUsed += room + 1
                }
                truncated = true
                break
            }
            kept.add(line)
            hitUsed += t
        }
        if (kept.isNotEmpty()) {
            sb.append("[相关记忆]\n")
            for (line in kept) sb.append(line).append('\n')
        }
        sb.append(close)
        val text = sb.toString()
        return Block(text, estTokens(text), kept.size, truncated, false)
    }

    /* ---------------- 注入到 messages（旧 system 拼接路径） ---------------- */

    /**
     * 最后一条 user 消息的正文（作为命中查询）。
     *
     * vc21：跳过**注入块**再取。BC-5b 起 body 尾部会追加「【系统注入·历史对话】」原文块与
     * 「【系统注入·记忆写入】」写入回执，二者都是 role=user；不跳过就会把注入块当问题，
     * 事实层便按错的查询去检索（真机 vc20 实测）。
     */
    fun lastUserText(messages: JArr?): String {
        if (messages == null) return ""
        for (i in messages.length() - 1 downTo 0) {
            val m = messages.optJSONObject(i) ?: continue
            if ("user" != m.optString("role")) continue
            val c = m.optString("content")
            val t = c.jtrim()
            if (t.startsWith(MARK_OPEN) || t.startsWith(INJECT_HEAD)) continue
            return c
        }
        return ""
    }

    /** 现有 messages 里是否已有注入块。 */
    fun hasBlock(messages: JArr?): Boolean = findBlockIndex(messages) >= 0

    private fun findBlockIndex(messages: JArr?): Int {
        if (messages == null) return -1
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            val c = m.optString("content")
            if (c.indexOf(MARK_OPEN) >= 0) return i
        }
        return -1
    }

    /**
     * 幂等注入：已有块 → 原位替换；第一条是 system → 追加到其尾部；否则新建 system 插到最前。
     * 工具循环每轮都会调用，必须幂等。
     */
    fun applyBlock(messages: JArr?, block: String?) {
        try {
            applyBlock0(messages, block)
        } catch (t: Throwable) {
            // 旧实现兜住 org.json 的 JSONException（Android put 会抛，JVM 版不抛）
        }
    }

    private fun applyBlock0(messages: JArr?, block: String?) {
        if (messages == null || block.isNullOrEmpty()) return
        val bi = findBlockIndex(messages)
        if (bi >= 0) {
            val m = messages.optJSONObject(bi) ?: return
            val c = m.optString("content")
            m.put("content", spliceBlock(c, block))
            return
        }
        if (messages.length() > 0) {
            val first = messages.optJSONObject(0)
            if (first != null && "system" == first.optString("role")) {
                val c = first.optString("content")
                first.put("content", if (c.isEmpty()) block else "$c\n\n$block")
                return
            }
        }
        val sys = JObj().put("role", "system").put("content", block)
        messages.put(null) // 占位，然后整体后移
        for (i in messages.length() - 1 downTo 1) messages.put(i, messages.get(i - 1))
        messages.put(0, sys)
    }

    /** 去掉块（开关关闭时用）；system 变空则删掉该条消息。 */
    fun removeBlock(messages: JArr?) {
        try {
            removeBlock0(messages)
        } catch (t: Throwable) {
        }
    }

    private fun removeBlock0(messages: JArr?) {
        val bi = findBlockIndex(messages)
        if (bi < 0) return
        val m = messages!!.optJSONObject(bi) ?: return
        var c = spliceBlock(m.optString("content"), "")
        c = c.jtrim()
        if (c.isEmpty()) {
            messages.remove(bi)
        } else {
            m.put("content", c)
        }
    }

    /** 把 content 中的块（含标记）替换为 block；block 为空则整段删除。 */
    fun spliceBlock(content0: String?, block: String?): String {
        val content = content0 ?: ""
        val a = content.indexOf(MARK_OPEN)
        if (a < 0) return if (block.isNullOrEmpty()) content else "$content\n\n$block"
        var b = content.indexOf(MARK_CLOSE, a)
        if (b < 0) b = content.length - MARK_CLOSE.length
        val end = b + MARK_CLOSE.length
        val head = content.substring(0, a).jtrim()
        val tail = if (end >= content.length) "" else content.substring(end).jtrim()
        val sb = StringBuilder()
        if (head.isNotEmpty()) sb.append(head)
        if (!block.isNullOrEmpty()) {
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(block)
        }
        if (tail.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append(tail)
        }
        return sb.toString()
    }

    /* ---------------- 规则写入（8a） ---------------- */

    /** 抽取结果。 */
    class Rule(
        val category: String,
        val text: String,
        /** 低置信：整句过长被截断或只是模糊触发词 → 进 proposals 等用户采纳。 */
        val lowConfidence: Boolean,
    )

    private val PREF_WORDS = arrayOf(
        "记住", "请记住", "要记住", "别忘了", "别忘记", "以后", "今后", "下次",
        "我习惯", "我通常", "我喜欢", "我不喜欢", "我讨厌", "我一般", "我偏好",
    )
    private val FACT_WORDS = arrayOf(
        "我的名字", "我叫", "我住在", "我的生日", "我在", "我的手机", "我的邮箱", "我的工作",
        "叫我", "我是", // vc239：用户拍板补的两个身份触发词
    )
    private val PLAN_WORDS = arrayOf(
        "明天", "后天", "下周", "周一", "周二", "周三", "周四", "周五", "周六", "周日", "提醒我",
    )

    /** 取包含触发词的那一句（。！？；换行分隔）；无则 null。 */
    fun sentenceWith(text0: String?, word0: String?): String? {
        if (text0 == null || word0 == null || word0.isEmpty()) return null
        val t = text0
        var start = 0
        var i = 0
        while (i <= t.length) {
            val end = i == t.length
            val c = if (end) '\n' else t[i]
            if (end || c == '。' || c == '！' || c == '？' || c == '；' || c == '\n' || c == '!' || c == '?' || c == ';') {
                val seg = t.substring(start, i).jtrim()
                if (seg.isNotEmpty() && seg.indexOf(word0) >= 0) return seg
                start = i + 1
            }
            i++
        }
        return null
    }

    /**
     * 规则抽取：命中「记住/以后/我习惯/别忘/我的X是」→ 取命中句（≤80 字）。
     * 返回 null 表示不是记忆类输入（必须静默，不能报错）。
     */
    fun extractRule(text: String?): Rule? {
        if (text == null) return null
        val t = text.jtrim()
        if (t.isEmpty()) return null
        var hit: String? = null
        var cat = "事实"
        var i = 0
        while (i < PREF_WORDS.size && hit == null) {
            hit = sentenceWith(t, PREF_WORDS[i])
            if (hit != null) cat = "偏好"
            i++
        }
        i = 0
        while (i < FACT_WORDS.size && hit == null) {
            hit = sentenceWith(t, FACT_WORDS[i])
            if (hit != null) cat = "事实"
            i++
        }
        i = 0
        while (i < PLAN_WORDS.size && hit == null) {
            hit = sentenceWith(t, PLAN_WORDS[i])
            if (hit != null) cat = "计划"
            i++
        }
        if (hit == null) return null
        // 「记住X」→ 去掉引导词，只留真正要记的内容
        val cleaned = stripLead(hit)
        if (cleaned.length < 2) return null
        val low = cleaned.length > MAX_ENTRY_CHARS
        val out = clipChars(norm(cleaned), MAX_ENTRY_CHARS)
        return Rule(cat, out, low)
    }

    private fun stripLead(s: String): String {
        var t = s
        val leads = arrayOf(
            "请记住", "要记住", "记住", "别忘了", "别忘记", "以后", "今后", "下次",
            "叫我", "我是", // vc239：与新触发词配对，剥掉引导词只留内容
        )
        for (lead in leads) {
            if (t.indexOf(lead) == 0) {
                t = t.substring(lead.length)
                break
            }
        }
        t = t.jtrim()
        // 去掉开头的逗号/冒号/空格
        while (t.isNotEmpty()) {
            val c = t[0]
            if (c == '，' || c == ',' || c == '：' || c == ':' || c == ' ') t = t.substring(1).jtrim() else break
        }
        return t
    }

    /* ---------------- 重复合并（8a-③） ---------------- */

    fun similarity(a: String?, b: String?): Double {
        val ba = bigrams(a)
        val bb = bigrams(b)
        if (ba.isEmpty() || bb.isEmpty()) {
            return if (a != null && a == b) 1.0 else 0.0
        }
        val sa = HashSet(ba)
        val sb = HashSet(bb)
        var inter = 0
        for (x in sa) if (x in sb) inter++
        val union = sa.size + sb.size - inter
        return if (union == 0) 0.0 else inter.toDouble() / union
    }

    /**
     * 追加一条记忆行：与已有条目相似度 >0.9 时替换旧行（用户最后写入优先），否则追加。
     * 返回新的 md 文本。
     */
    fun appendOrMerge(md: String?, newLine: String): String {
        val base = md ?: ""
        val lines = entryLines(base)
        val raw = ArrayList<String?>(javaSplitLines(base, keepTrailing = true))
        val newBody = bodyOf(newLine)
        var target = -1
        for (i in lines.indices) {
            if (lines[i] == newLine) {
                target = i
                break
            }
        }
        if (target < 0) {
            for (i in lines.indices) {
                if (similarity(bodyOf(lines[i]), newBody) > 0.9) {
                    target = i
                    break
                }
            }
        }
        if (target >= 0) {
            val old = lines[target]
            var seen = -1
            for (i in raw.indices) {
                val r = raw[i]
                if (r != null && r.jtrim() == old) {
                    seen++
                    if (seen == target) {
                        raw[i] = newLine
                        break
                    }
                }
            }
            return joinLines(raw)
        }
        val trimmed = base.jtrim()
        if (trimmed.isEmpty()) return "$newLine\n"
        return "$trimmed\n$newLine\n"
    }

    /** 条目行的正文部分（去掉 "- [类别] MM-dd " 前缀和 "(src:...)" 后缀）。 */
    fun bodyOf(line0: String?): String {
        if (line0 == null) return ""
        var s = line0.jtrim()
        val a = s.indexOf("] ")
        if (s.startsWith("- [") && a > 0) s = s.substring(a + 2)
        // 去掉开头的 MM-dd
        if (s.length > 6 && s[2] == '-' && isDigit(s[0]) && isDigit(s[1]) &&
            isDigit(s[3]) && isDigit(s[4]) && s[5] == ' '
        ) {
            s = s.substring(6)
        }
        // (src:...) 标记可能不在行尾（用户在其后追加了文字）——只剔除标记本身
        val src = s.lastIndexOf("(src:")
        if (src >= 0) {
            val close = s.indexOf(')', src + 5)
            if (close > src) {
                val before = s.substring(0, src).jtrim()
                val after = s.substring(close + 1).jtrim()
                s = if (after.isEmpty()) before else "$before $after".jtrim()
            }
        }
        return s.jtrim()
    }

    private fun isDigit(c: Char): Boolean = c in '0'..'9'

    private fun joinLines(raw: List<String?>): String {
        val sb = StringBuilder()
        for (i in raw.indices) {
            if (i > 0) sb.append('\n')
            sb.append(raw[i] ?: "")
        }
        var s = sb.toString()
        if (!s.endsWith("\n")) s += "\n"
        return s
    }

    /** 从 memory 文本里删除第 index 条条目行（保留其它行）。返回 null 表示不存在。 */
    fun removeEntry(md: String?, index: Int): String? {
        if (md == null || index < 0) return null
        val raw = ArrayList<String?>(javaSplitLines(md, keepTrailing = true))
        var seen = -1
        for (i in raw.indices) {
            val r = raw[i]
            if (r != null && r.jtrim().startsWith("- [")) {
                seen++
                if (seen == index) {
                    raw[i] = null
                    return joinLines(raw)
                }
            }
        }
        return null
    }

    /** 取第 index 条条目行；不存在返回 null。 */
    fun entryAt(md: String?, index: Int): String? {
        val lines = entryLines(md)
        if (index < 0 || index >= lines.size) return null
        return lines[index]
    }

    /** 替换第 index 条条目行为新行；返回 null 表示不存在。 */
    fun replaceEntry(md: String?, index: Int, newLine: String): String? {
        if (md == null || index < 0) return null
        val raw = ArrayList<String?>(javaSplitLines(md, keepTrailing = true))
        var seen = -1
        for (i in raw.indices) {
            val r = raw[i]
            if (r != null && r.jtrim().startsWith("- [")) {
                seen++
                if (seen == index) {
                    val indent = r.substring(0, r.indexOf('-'))
                    raw[i] = indent + newLine
                    return joinLines(raw)
                }
            }
        }
        return null
    }
}
