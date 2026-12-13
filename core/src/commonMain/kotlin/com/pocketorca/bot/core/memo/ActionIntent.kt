package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.tools.Calc

/**
 * 动作意图的确定性识别（P0-1，对应 AUDIT-1213 缺陷①）。
 *
 * 病根（1213 真机实测）：4B 对「算一下 88×77」「记到便签：明天买牛奶」这类**能机械判定**的指令，
 * 照样零工具调用 + 心算错 + 谎报「已记到便签」。既然意图可以由用户原话一句判定，
 * 就不能赌模型——这类动作在组请求前由系统确定性做掉（与 vc23 写入短路同一思路）。
 *
 * 两通道（互不重叠的边界）：
 *  - [note]：提到「便签」→ 产物层便签文件。与事实层 [WriteIntent]（记住/记一下）严格分开，
 *    后者写 facts 表；前者写 便签.md，双写冲突的预防点是「便签」这个词。
 *  - [calc]：出现算式（数字+运算符，≥2 个数字）或「算一下/等于多少」等线索 → 本地求值，
 *    结果作为上下文事实前置（由 App 注入 + AgentLoopRunner 终答校验）。
 *
 * 只做**抽取**，不做副作用：写文件、调工具由调用方执行（好测、好回放）。
 */
object ActionIntent {

    /** 便签写入意图：content 是剥掉引导语的正文。 */
    data class NoteHit(val text: String)

    /** 计算意图：expr 是抽出的算式（已换半角），value 是 [Calc] 的确定性结果。 */
    data class CalcHit(val expr: String, val value: String)

    // ---------------------------------------------------------------- note

    /** 写入型前缀（长词在前，命中后整段剥掉）。 */
    private val NOTE_WRITE_PREFIXES = arrayOf(
        "帮我记到便签", "帮忙记到便签", "帮我记进便签", "帮我写进便签", "帮我写到便签",
        "帮我记个便签", "帮我加个便签", "帮我加条便签",
        "记到便签", "记进便签", "记入便签", "记个便签", "记条便签",
        "写到便签", "写进便签", "写入便签", "加入便签", "加到便签",
        "便签里记", "便签记一下", "在便签里记", "便签帮我记",
    )

    /** 查看型说法：不是写，直接不命中（交给模型/工具）。 */
    private val NOTE_READ = arrayOf(
        "看看便签", "查看便签", "看一看便签", "便签有什么", "便签里有什么",
        "列一下便签", "便签清单", "念一下便签", "便签里写了什么", "读一下便签",
    )

    /** 疑问线索：命中即视为「不是纯写入」，交给正常问答链路。 */
    private val QUESTION_CUES = arrayOf(
        "什么", "几", "多少", "哪", "吗", "呢", "怎么", "为什么", "是否", "?", "？",
    )

    private const val NOTE_LEAD = " \t\n:：,，、。;；"
    private const val NOTE_TAIL = "。.！!？?~～ \t\n"

    fun note(text: String?): NoteHit? {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty() || !t.contains("便签")) return null
        if (NOTE_READ.any { t.contains(it) }) return null
        var rest: String? = null
        for (p in NOTE_WRITE_PREFIXES) {
            if (t.startsWith(p)) {
                rest = t.substring(p.length)
                break
            }
        }
        if (rest == null) return null
        var content = rest.trimStart { it in NOTE_LEAD }.jtrim()
        if (content.startsWith("一下")) content = content.substring(2).trimStart { it in NOTE_LEAD }.jtrim()
        content = content.trimEnd { it in NOTE_TAIL }.jtrim()
        if (content.length < 1 || content.length > 200) return null
        // 带问号的句子不当便签正文（说明这句话里有别的问题要答，交给模型）
        if (QUESTION_CUES.any { content.contains(it) }) return null
        return NoteHit(content)
    }

    // ---------------------------------------------------------------- calc

    /** 触发计算需要出现的线索词/符号（「-」刻意不列：日期 2026-12-13 会误命中）。 */
    private val CALC_CUES = arrayOf("算", "计算", "等于", "多少", "乘", "加", "减", "除", "×", "÷", "*", "/", "+")

    private const val EXPR_CHARS = "0123456789.+-*/%^() "

    fun calc(text: String?): CalcHit? {
        val raw = Norm.text(text ?: "").jtrim()
        if (raw.isEmpty()) return null
        if (CALC_CUES.none { raw.contains(it) }) return null

        val t = raw
            .replace("乘以", "*").replace("乘上", "*").replace("乘", "*")
            .replace("除以", "/").replace("除", "/")
            .replace("加上", "+").replace("加", "+")
            .replace("减去", "-").replace("减", "-")
            .replace("×", "*").replace("÷", "/")
            .replace("（", "(").replace("）", ")")

        var best: String? = null
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c.isDigit() || c == '.' || c == '(') {
                var j = i
                while (j < t.length && t[j] in EXPR_CHARS) j++
                val cand = t.substring(i, j).trim()
                if (cand.length >= 3 && looksLikeExpr(cand) && (best == null || cand.length > best!!.length)) {
                    best = cand
                }
                i = j
            } else {
                i++
            }
        }
        val expr = best ?: return null
        val compact = expr.replace(" ", "")
        val value = try {
            Calc.evalText(compact)
        } catch (_: Throwable) {
            return null
        }
        return CalcHit(compact, value)
    }

    /**
     * 至少两个数字 + 至少一个二元运算符；日期/电话形态（2026-12-13、138-0013）拒掉。
     */
    private fun looksLikeExpr(s: String): Boolean {
        if (s.length < 3) return false
        if (DATE_LIKE.matches(s.replace(" ", ""))) return false
        val nums = NUMBER.findAll(s).count()
        if (nums < 2) return false
        var binary = false
        for (k in 0 until s.length) {
            val ch = s[k]
            if (ch == '+' || ch == '*' || ch == '/' || ch == '%' || ch == '^') binary = true
            if (ch == '-') {
                // 前面是数字或右括号才算二元减号（负号不算）
                val prev = s.getOrNull(k - 1)
                if (prev != null && (prev.isDigit() || prev == ')')) binary = true
            }
        }
        return binary
    }

    private val NUMBER = Regex("\\d+(?:\\.\\d+)?")
    private val DATE_LIKE = Regex("\\d{4}-\\d{1,2}-\\d{1,2}")

    // ---------------------------------------------------------- 时间问题

    private val TIME_ASKS = arrayOf(
        "今天几号", "今天几月几号", "今天是几月几号", "今天日期", "今天是哪一天", "今天星期几",
        "几号了", "星期几", "现在几点", "现在时间", "现在是什么时间", "几点了",
    )

    /**
     * 纯时间问题（「今天几号」「现在几点」）：长度 ≤14，可由系统直接答。
     * 实测事故（vc24 真机）：模型被问「今天几号」时没调 now，答成「星期一」（实为星期日）——
     * 时间是最不该赌模型的确定性事实，和 calc 一样前移。
     */
    fun isTimeQuestion(text: String?): Boolean {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty() || t.length > 14) return false
        var rest = t
        val hit = TIME_ASKS.firstOrNull { t.contains(it) } ?: return false
        rest = rest.replace(hit, "")
        for (p in TIME_NOISE) rest = rest.replace(p, "")
        rest = rest.trim { it in " ,，。.？?！!~～" }
        // 去掉问时间的部分后还有实质内容（如「今天几号发工资」）→ 不是纯时间问题
        return rest.length < 2
    }

    /** 时间问句里的寒暄/语气成分（剥掉后仍应为空）。 */
    private val TIME_NOISE = arrayOf(
        "帮我看看", "帮我看下", "帮我", "帮忙", "请问", "告诉", "看一下", "看看", "查一下",
        "现在", "今天", "是", "了", "呀", "呢", "啊", "嘛", "的", "请问一下",
    )

    /** 句子里只要问到了时间（如「记住X，顺便告诉我今天几号」），就值得前置一条准确时间。 */
    fun hasTimeAsk(text: String?): Boolean {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty()) return false
        return TIME_ASKS.any { t.contains(it) }
    }
}
