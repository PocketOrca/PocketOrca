package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.tools.Calc
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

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
        // i18n Beta：英文写便签说法
        "write a note", "add a note", "make a note", "note down", "add to my notes",
    )

    /** 查看型说法：不是写，直接不命中（交给模型/工具）。 */
    private val NOTE_READ = arrayOf(
        "看看便签", "查看便签", "看一看便签", "便签有什么", "便签里有什么",
        "列一下便签", "便签清单", "念一下便签", "便签里写了什么", "读一下便签",
        // i18n Beta：英文查看便签说法（撇号两种写法都钉）
        "show my notes", "my notes", "list my notes", "read my notes", "in my notes",
    )

    /** 疑问线索：命中即视为「不是纯写入」，交给正常问答链路。 */
    private val QUESTION_CUES = arrayOf(
        "什么", "几", "多少", "哪", "吗", "呢", "怎么", "为什么", "是否", "?", "？", "what", "how", "when", "who", "why", "which"
    )

    private const val NOTE_LEAD = " \t\n:：,，、。;；"
    private const val NOTE_TAIL = "。.！!？?~～ \t\n"

    /** 查看/列出便签的说法线索（配合「便签」二字判读向；vc60）。 */
    private val NOTE_READ_CUES = arrayOf(
        "看看", "看一下", "查看", "有什么", "写了什么", "记了什么", "列一下", "列出", "念", "读",
        "清单", "有哪些", "内容", "显示", "有哪些便签", "里面记了", "里都记了",
    )

    /** 便签读取意图（vc60）：真机「便签里都记了什么？」4B 零工具调用，把 [备忘] 事实当便签列出。 */
    fun isNoteRead(text: String?): Boolean {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty() || (!t.contains("便签") && !t.contains("note", ignoreCase = true))) return false
        if (note(t) != null) return false
        return NOTE_READ.any { t.contains(it, ignoreCase = true) } || NOTE_READ_CUES.any { t.contains(it, ignoreCase = true) }
    }

    // ------------------------------------------------------- 产物列表（vc61）

    /** 产物名词：问的是这些对象的清单。 */
    private val ARTIFACT_NOUNS = arrayOf(
        "文章", "产物", "文档", "清单文件",
        // i18n Beta：英文产物名词
        "article", "artifact", "document", "essay",
    )

    /** 列表线索词（足够具体，避免「写文章」「读那篇」误命中）。 */
    private val ARTIFACT_LIST_CUES = arrayOf(
        "which articles", "my saved", "list my articles", "what did i save", "what did you save",
        "保存过", "存过", "保存了哪些", "保存过哪些", "有哪些", "写过哪些", "列一下", "列出",
        "列出来", "清单", "列表", "都有哪些", "都保存了", "存了哪些", "我保存", "我写过",
    )

    /** 读向线索：是读某篇原文，不是列清单。 */
    private val ARTIFACT_READ_CUES = arrayOf("读一下", "念给", "打开", "那篇", "全文", "read the article", "read that", "open the article")

    /**
     * 产物列表意图（vc61）：真机「我保存过哪些文章」4B 零工具调用，凭上下文答出旧列表（漏新存的）。
     * 与便签读取同思路：能由原话机械判定的清单查询，确定性调 list_artifacts。
     */
    fun isArtifactList(text: String?): Boolean {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty()) return false
        if (ARTIFACT_NOUNS.none { t.contains(it, ignoreCase = true) }) return false
        if (ARTIFACT_READ_CUES.any { t.contains(it, ignoreCase = true) }) return false
        return ARTIFACT_LIST_CUES.any { t.contains(it, ignoreCase = true) }
    }

    // ------------------------------------------------------ 到期便签查询（v0.1.1 #1）

    /** 到期查询触发词：必须同时含「到期/过期」与便签类名词（防「会员什么时候到期」误短路）。 */
    private val DUE_NOTE_NOUNS = arrayOf("便签", "待办", "提醒", "note", "todo", "to-do")

    private val DUE_NOTE_CUES = arrayOf("到期", "过期", "due", "expire", "expiring")

    /**
     * 到期便签查询意图（v0.1.1 #1）：「有什么到期的事/过期便签有哪些」→ 确定性查 until<=今天，
     * 零模型。便签的 until 由 note 工具 add 时的「有效期至」写入（DDL v3 列在位）。
     * 双闸：名词+线索缺一不触发——「宽带什么时候到期」不是便签问题。
     */
    fun isDueNotes(text: String?): Boolean {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty()) return false
        if (DUE_NOTE_CUES.none { t.contains(it, ignoreCase = true) }) return false
        return DUE_NOTE_NOUNS.any { t.contains(it, ignoreCase = true) }
    }

    // ------------------------------------------------------ 记忆盘点（v0.1.1 #3）

    /** 「你都知道我什么」类盘点问法。刻意不含裸「记住/记得」——那两句归 WriteIntent 写入链。 */
    private val INVENTORY_CUES = arrayOf(
        "都知道我什么", "都知道我", "知道我什么", "知道我多少", "了解我什么", "了解我多少",
        "记得我什么", "记得我哪些", "记住了什么", "记住了哪些", "记忆盘点", "盘点记忆",
        "我的记忆有哪些", "我的记忆都有", "你还记得什么", "你记得什么", "我的资料",
        "what do you know about me", "what do you remember about me", "what have you remembered",
    )

    /** 写入/修改型说法不盘点（「帮我记住…」「改到…」走写入链）。 */
    private val INVENTORY_WRITE_CUES = arrayOf("帮我记", "帮忙记", "记到", "记进", "写入", "改成", "改到", "帮我设", "remember that", "remind")

    /**
     * 记忆盘点意图（v0.1.1 #3，信任卖点）：列出事实层全部生效条目，确定性直答零模型。
     * 「帮我记住X」等写入句由 INVENTORY_WRITE_CUES 挡回（写入链在 stream 里先判 WriteIntent）。
     */
    fun isMemoryInventory(text: String?): Boolean {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty()) return false
        if (INVENTORY_WRITE_CUES.any { t.contains(it, ignoreCase = true) }) return false
        return INVENTORY_CUES.any { t.contains(it, ignoreCase = true) }
    }

    // ------------------------------------------------------ 单位换算（v0.1.1 #2）

    /**
     * 单位换算意图：「5公斤等于多少斤 / 72℉换算成℃」→ UnitConvert 本地换算表确定性直答。
     * 必须排在 [calc] 之前：换算句常含「等于多少」CALC_CUES，但抽不出二元算式；
     * 即便抽得出（如 72-32 形态）也必须按换算语义处理，不能当算术。
     */
    fun unit(text: String?) = com.pocketorca.bot.core.tools.UnitConvert.convert(text)

    /** 倒装便签：「把明天要交电费记到便签」/「将X写到便签」（vc60）。 */
    private val NOTE_INVERT = Regex("(?:把|将)(.+?)(?:记到|记进|记入|写到|写进|写入|加入|加到)便签(.*)$")

    fun note(text: String?): NoteHit? {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty() || (!t.contains("便签") && !t.contains("note", ignoreCase = true))) return null
        if (NOTE_READ.any { t.contains(it, ignoreCase = true) }) return null
        var rest: String? = null
        for (p in NOTE_WRITE_PREFIXES) {
            if (t.startsWith(p)) {
                rest = t.substring(p.length)
                break
            }
        }
        // 裸「便签」引导式（NF-1224）：「便签，X」/「便签：X」等，标点后剥引导直接写入。
        // 空格式「便签 X」不做（「便签本」「便签清单」会误命中）；读取/问句由上方 NOTE_READ
        // 与下方 QUESTION_CUES 闸门照常否决。
        if (rest == null && t.startsWith("便签")) {
            val c = t.getOrNull(2)
            if (c == '，' || c == '：' || c == ',' || c == ':') {
                rest = t.substring(3)
            }
        }
        if (rest == null) {
            val m = NOTE_INVERT.find(t)
            if (m != null) {
                val tail = m.groupValues[2].trimStart { it in NOTE_LEAD }.jtrim()
                // 便签后还跟着别的问题（「，几号截止？」）→ 交回模型，不当纯写入
                if (tail.isNotEmpty() && QUESTION_CUES.any { tail.contains(it, ignoreCase = true) }) return null
                rest = m.groupValues[1]
            }
        }
        if (rest == null) return null
        var content = rest.trimStart { it in NOTE_LEAD }.jtrim()
        if (content.startsWith("一下")) content = content.substring(2).trimStart { it in NOTE_LEAD }.jtrim()
        content = content.trimEnd { it in NOTE_TAIL }.jtrim()
        if (content.length < 1 || content.length > 200) return null
        // 带问号的句子不当便签正文（说明这句话里有别的问题要答，交给模型）
        if (QUESTION_CUES.any { content.contains(it, ignoreCase = true) }) return null
        return NoteHit(content)
    }

    /**
     * vc90：便签正文的到期时间（毫秒，0=不限期）。取正文里的时间词（今天/明天/周五/X月X日…）
     * 经 untilMs 绝对化；「所指日结束」编码为次日零点。认不出时间词返回 0（普通便签不进到期清单）。
     */
    fun noteUntilMs(text: String?, nowMs: Long): Long {
        val w = Norm.timeWordIn(text)
        if (w.isEmpty()) return 0L
        val direct = Norm.untilMs(w, nowMs)
        if (direct > 0) return direct
        // 「12月31日交电费」类：timeWordIn 只回「月日」，回落整句 date 解析（正则锚定全文，安全）
        return Norm.untilMs(Norm.date(text, nowMs), nowMs)
    }

    // ---------------------------------------------------------------- calc

    /** 触发计算需要出现的线索词/符号（「-」刻意不列：日期 2026-12-13 会误命中）。 */
    private val CALC_CUES = arrayOf("算", "计算", "等于", "多少", "乘", "加", "减", "除", "×", "÷", "*", "/", "+", "calculate", "equals", "times", "plus", "minus", "divided by", "how much")

    private const val EXPR_CHARS = "0123456789.+-*/%^() "

    fun calc(text: String?): CalcHit? {
        val raw = Norm.text(text ?: "").jtrim()
        if (raw.isEmpty()) return null
        if (CALC_CUES.none { raw.contains(it, ignoreCase = true) }) return null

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
        // i18n Beta：英文时间问句（撇号两种写法都钉）
        "what time is it", "what's the time", "whats the time", "what day is it",
        "today's date", "todays date", "what's today", "whats today", "the date today",
    )

    /**
     * 纯时间问题（「今天几号」「现在几点」）：长度 ≤14，可由系统直接答。
     * 实测事故（vc24 真机）：模型被问「今天几号」时没调 now，答成「星期一」（实为星期日）——
     * 时间是最不该赌模型的确定性事实，和 calc 一样前移。
     */
    fun isTimeQuestion(text: String?): Boolean {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty() || t.length > 40) return false
        var rest = t
        val hit = TIME_ASKS.firstOrNull { t.contains(it, ignoreCase = true) } ?: return false
        rest = rest.replace(hit, "", ignoreCase = true)
        for (p in TIME_NOISE) rest = rest.replace(p, "", ignoreCase = true)
        rest = rest.trim { it in " ,，。.？?！!~～" }
        // 去掉问时间的部分后还有实质内容（如「今天几号发工资」）→ 不是纯时间问题
        return rest.length < 2
    }

    /** 时间问句里的寒暄/语气成分（剥掉后仍应为空）。 */
    private val TIME_NOISE = arrayOf(
        "帮我看看", "帮我看下", "帮我", "帮忙", "请问", "告诉", "看一下", "看看", "查一下",
        "现在", "今天", "是", "了", "呀", "呢", "啊", "嘛", "的", "请问一下",
        // i18n Beta：英文寒暄/语气成分
        "please", "tell me", "is", "the", "what", "whats", "what's", "day", "date", "time",
    )

    /** 句子里只要问到了时间（如「记住X，顺便告诉我今天几号」），就值得前置一条准确时间。 */
    fun hasTimeAsk(text: String?): Boolean {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty()) return false
        return TIME_ASKS.any { t.contains(it, ignoreCase = true) }
    }

    // ---------------------------------------------------------- 日期上下文（vc60）

    /** 问日期的线索：哪天/几号/什么时候/还有几天/星期几… */
    private val DATE_ASKS = arrayOf(
        "how many days", "how long until", "how long", "when is", "days until",
        "几号", "哪天", "哪一天", "什么时候", "还有几天", "还有多少天", "还有多久", "几天", "多久",
        "星期几", "周几", "几月几", "哪周", "几号前", "是周几",
    )

    /** 句中的相对日期短语（先匹配带星期的周几，再匹配单日词）。 */
    private val DATE_PHRASE = Regex(
        "(?:(?:下下|下|这|本|上)(?:周|星期)|(?:周|星期))[一二三四五六日天]|大后天|后天|明天|今天|昨天|前天",
    )
    private val WEEK_PHRASE = Regex("^(下下|下|这|本|上)?(?:周|星期)([一二三四五六日天])$")
    private val DOW_NAMES = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    /**
     * vc60 日期上下文：问日期的句子里如果带相对日期短语（「下周三去杭州还有几天」），
     * 系统把今天、目标日、天数算好前置进上下文——实测 4B 会把 4 天答成 5 天/2 天，
     * 还会乱调 calc(expr="3")。没有相对短语时也前置「今天是…」，并禁止自行补天数。
     * 不命中日期类问句 → null。
     */
    fun dateContext(
        text: String?,
        nowMs: Long,
        tz: TimeZone = TimeZone.currentSystemDefault(),
    ): String? {
        val t = Norm.text(text ?: "").jtrim()
        if (t.isEmpty()) return null
        if (DATE_ASKS.none { t.contains(it, ignoreCase = true) }) return null
        val todayIso = Norm.msToIso(nowMs, tz)
        val todayMs = Norm.isoToMs(todayIso, tz)
        if (todayMs <= 0) return null
        val todayDow = DOW_NAMES[localAt(nowMs, tz).dayOfWeek.isoDayNumber - 1]
        val sb = StringBuilder()
        sb.append("【系统注入·日期】今天是 ").append(todayIso).append(" ").append(todayDow).append("。")
        val m = DATE_PHRASE.find(t)
        if (m != null) {
            val phrase = m.value
            val iso = phraseIso(phrase, nowMs, tz)
            if (iso.isNotEmpty()) {
                val targetMs = Norm.isoToMs(iso, tz)
                val days = (targetMs - todayMs) / 86_400_000L
                sb.append("「").append(phrase).append("」= ").append(iso).append(" ")
                    .append(DOW_NAMES[LocalDate.parse(iso).dayOfWeek.isoDayNumber - 1]).append("，")
                when {
                    days == 0L -> sb.append("就是今天。")
                    days > 0 -> sb.append("距今 ").append(days).append(" 天（还有 ").append(days).append(" 天）。")
                    else -> sb.append("已过去 ").append(-days).append(" 天。")
                }
            }
        }
        sb.append("回答日期、星期或天数必须用这条里算好的值，不要心算；没有给出具体日期时不要自己补「还有几天」。")
        return sb.toString()
    }

    private fun phraseIso(phrase: String, nowMs: Long, tz: TimeZone): String {
        val wm = WEEK_PHRASE.matchEntire(phrase)
        if (wm != null) {
            val ch = wm.groupValues[2]
            val di = "一二三四五六".indexOf(ch) + 1
            val dow = if (di == 0) 7 else di
            var extraDays = 0L
            val pref = when (wm.groupValues[1]) {
                "下下" -> {
                    extraDays = 7
                    "下周"
                }
                "下" -> "下周"
                "上" -> "上周"
                else -> "本周"
            }
            val base = Norm.weekIso(pref, dow, nowMs, tz)
            if (base.isEmpty()) return ""
            return if (extraDays > 0) Norm.msToIso(Norm.isoToMs(base, tz) + extraDays * 86_400_000L, tz) else base
        }
        return Norm.date(phrase, nowMs, tz)
    }

    private fun localAt(ms: Long, tz: TimeZone) =
        kotlinx.datetime.Instant.fromEpochMilliseconds(ms).toLocalDateTime(tz)
}
