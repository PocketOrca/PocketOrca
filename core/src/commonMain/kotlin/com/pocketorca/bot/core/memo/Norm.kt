package com.pocketorca.bot.core.memo

import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime

/**
 * 归一化 —— 实体别名 / 同义谓词 / 时间绝对化（自 LLM 侧 Norm.java 平移，行为等价）。
 *
 * 落库口径：ent/pred/val 存规范值（消歧、注入、去重用），alias 存用户原话（回显用）；
 * 时间一律换算成 ISO 日期（yyyy-MM-dd），相对词按「写入当时的系统时间」换算。
 *
 * 时区口径与旧实现一致：默认取系统时区（旧代码 SimpleDateFormat 无显式 TZ）。
 * 测试用 [Asia/Shanghai] 显式传入，保证字节稳定。
 */
object Norm {

    private val ENT: Array<Array<String>> = arrayOf(
        arrayOf("我妈", "妈妈"), arrayOf("母亲", "妈妈"), arrayOf("老妈", "妈妈"), arrayOf("娘", "妈妈"),
        arrayOf("我爸爸", "爸爸"), arrayOf("父亲", "爸爸"), arrayOf("老爸", "爸爸"),
        arrayOf("老婆", "老婆"), arrayOf("爱人", "老婆"), arrayOf("媳妇", "老婆"), arrayOf("妻子", "老婆"), arrayOf("太太", "老婆"),
        arrayOf("老公", "老公"), arrayOf("丈夫", "老公"), arrayOf("先生", "老公"),
        arrayOf("女儿", "女儿"), arrayOf("闺女", "女儿"), arrayOf("女儿宝", "女儿"), arrayOf("儿子", "儿子"),
        arrayOf("海康威视", "海康"), arrayOf("宁德时代", "宁德"), arrayOf("招商银行", "招行"),
        arrayOf("中国平安", "平安"), arrayOf("平安保险", "平安"), arrayOf("格力电器", "格力"),
        arrayOf("中国神华", "神华"), arrayOf("腾讯控股", "腾讯"), arrayOf("阿里巴巴", "阿里"),
        arrayOf("字节跳动", "字节"), arrayOf("萤石", "萤石"), arrayOf("萤石网络", "萤石"),
        arrayOf("杭州", "杭州"), arrayOf("上海", "上海"), arrayOf("北京", "北京"),
        arrayOf("我", "我"), arrayOf("本人", "我"), arrayOf("自己", "我"),
    )

    private val PRED: Array<Array<String>> = arrayOf(
        arrayOf("过生日", "生日"), arrayOf("生日日期", "生日"), arrayOf("哪天生日", "生日"),
        arrayOf("持有", "持仓股数"), arrayOf("持仓", "持仓股数"), arrayOf("拿着", "持仓股数"),
        arrayOf("有多少股", "持仓股数"), arrayOf("持股", "持仓股数"), arrayOf("股数", "持仓股数"),
        arrayOf("几号", "日期"), arrayOf("哪天", "日期"), arrayOf("日期", "日期"),
        arrayOf("电话", "手机号"), arrayOf("手机号", "手机号"), arrayOf("电话号码", "手机号"),
        arrayOf("住在", "居住地"), arrayOf("居住地", "居住地"), arrayOf("家在", "居住地"), arrayOf("住哪", "居住地"),
        arrayOf("工作", "职业"), arrayOf("职业", "职业"), arrayOf("干什么的", "职业"),
        arrayOf("公司", "公司"), arrayOf("单位", "公司"),
        arrayOf("邮箱", "邮箱"), arrayOf("email", "邮箱"), arrayOf("邮件", "邮箱"),
        arrayOf("名字", "姓名"), arrayOf("姓名", "姓名"), arrayOf("叫什么", "姓名"),
        arrayOf("身高", "身高"), arrayOf("体重", "体重"), arrayOf("生日", "生日"),
        // vc81：车句拆键。「我的车是黑色途观」此前无键可拆 → 整句落 note 永不取代，
        // 同谓词 supersede 失效（1225 演示预验实锤，被迫弃车改生日）。单字键对
        // Recall.expandPreds 无影响（它跳过 <2 字键），只影响 predicateIn/splitSentence。
        arrayOf("车型", "车"), arrayOf("车", "车"),
    )

    private val CN_NUM = arrayOf("零", "一", "二", "三", "四", "五", "六", "七", "八", "九", "十")

    // ---------- 词典只读访问（Recall 查询改写用；不暴露本体） ----------
    val entCount: Int get() = ENT.size
    fun entKey(i: Int): String = ENT[i][0]
    fun entValue(i: Int): String = ENT[i][1]
    val predCount: Int get() = PRED.size
    fun predKey(i: Int): String = PRED[i][0]
    fun predValue(i: Int): String = PRED[i][1]

    // ---------- 文本基础归一 ----------

    /** 全角数字/字母 → 半角，去首尾空白与尾部标点。 */
    fun text(s: String?): String {
        if (s == null) return ""
        val sb = StringBuilder(s.length)
        for (ch0 in s) {
            var c = ch0
            if (c in '\uFF10'..'\uFF19') c = (c - '\uFF10' + '0'.code).toChar()
            else if (c in '\uFF21'..'\uFF3A') c = (c - '\uFF21' + 'A'.code).toChar()
            else if (c in '\uFF41'..'\uFF5A') c = (c - '\uFF41' + 'a'.code).toChar()
            sb.append(c)
        }
        var t = jTrim(sb.toString())
        while (t.isNotEmpty()) {
            val c = t[t.length - 1]
            if (c == '。' || c == '，' || c == ',' || c == '.' || c == '！' || c == '!' || c == '；' || c == ';') {
                t = jTrim(t.substring(0, t.length - 1))
            } else break
        }
        return t
    }

    // ---------- 实体 ----------

    /** 实体归一：去「我的/我家的/你的/他的/她的」前缀 → 别名表 → 原词。 */
    fun entity(raw: String?): String {
        var t = text(raw)
        if (t.isEmpty()) return ""
        val lead = arrayOf("我的", "我家的", "你的", "他的", "她的")
        for (p in lead) {
            if (t.startsWith(p)) { t = jTrim(t.substring(p.length)); break }
        }
        for (e in ENT) if (e[0] == t) return e[1]
        return t
    }

    /** 从一句话里认实体（迁移旧条目行用）：别名表最长优先；无命中返回 ""。 */
    fun entityIn(sentence: String?): String {
        val t = text(sentence)
        if (t.isEmpty()) return ""
        var best = ""
        var bestLen = 0
        for (e in ENT) {
            val k = e[0]
            if (k.length > bestLen && t.contains(k)) { best = e[1]; bestLen = k.length }
        }
        return best
    }

    // ---------- 谓词 ----------

    fun predicate(raw: String?): String {
        val t = text(raw)
        if (t.isEmpty()) return ""
        for (p in PRED) if (p[0] == t) return p[1]
        return t
    }

    /** 从一句话里认谓词（迁移旧条目行用）：同义表最长优先；无命中返回 ""。 */
    fun predicateIn(sentence: String?): String {
        val t = text(sentence)
        if (t.isEmpty()) return ""
        var best = ""
        var bestLen = 0
        for (p in PRED) {
            val k = p[0]
            if (k.length > bestLen && t.contains(k)) { best = p[1]; bestLen = k.length }
        }
        return best
    }

    // ---------- 句子剥值（vc74）----------

    /**
     * 从「X的生日是三月十八」类陈述句里剥出 实体/谓词/值。
     *
     * vc74 前的实锤：WriteIntent 写入路径把整句当 value —— (我,生日,我女儿的生日是三月十八)，
     * ent 把「女儿」吞进值里、值带着整句。修法：谓词归一取 predicateIn，谓词原词定位取**最长键、
     * 同长取最早**（「生日日期」优先于「生日」）；值=谓词后剥掉「是/为/在/叫」等系词；
     * 实体=谓词前剥尾「的」再走 entity() 归一，剩余以「我」开头且不止一字再剥一层（我女儿→女儿）。
     * 返回 null = 不构成可拆的三元组，调用方回落旧行为（ent=我、val=整句）。
     */
    fun splitSentence(sentence: String?): Triple<String, String, String>? {
        val t = text(sentence)
        if (t.isEmpty()) return null
        val pred = predicateIn(t)
        if (pred.isEmpty()) return null
        var key: String? = null
        var idx = -1
        for (p in PRED) {
            if (p[1] != pred) continue
            val i = t.indexOf(p[0])
            if (i < 0) continue
            val k = key
            if (k == null || p[0].length > k.length || (p[0].length == k.length && i < idx)) {
                key = p[0]; idx = i
            }
        }
        val kk = key ?: return null
        var ent = entity(t.substring(0, idx).trimEnd('的'))
        if (ent.length > 1 && ent.startsWith("我")) ent = ent.substring(1)
        if (ent.isEmpty()) ent = "我"
        var v = t.substring(idx + kk.length)
        v = v.trimStart { it in "是为在叫:：的" }
        v = v.trimEnd { it in "。．.！!？?，,；;" }.jtrim()
        if (v.isEmpty()) return null
        return Triple(ent, pred, v)
    }

    // ---------- 时间绝对化 ----------

    /** ISO 日期 → 毫秒（解析失败返回 0）。语义同 SimpleDateFormat("yyyy-MM-dd")，按本地时区零点。 */
    fun isoToMs(iso: String?, tz: TimeZone = TimeZone.currentSystemDefault()): Long {
        if (iso == null || iso.length < 8) return 0
        return try {
            LocalDate.parse(iso.substring(0, 10)).atStartOfDayIn(tz).toEpochMilliseconds()
        } catch (t: Throwable) {
            0L
        }
    }

    /** 毫秒 → ISO 日期。 */
    fun msToIso(ms: Long, tz: TimeZone = TimeZone.currentSystemDefault()): String {
        val d = kotlinx.datetime.Instant.fromEpochMilliseconds(ms).toLocalDateTime(tz).date
        return pad(d.year, 4) + "-" + pad(d.monthNumber, 2) + "-" + pad(d.dayOfMonth, 2)
    }

    /**
     * 「下周X / 这周X / 本周X / 上周X」→ ISO 日期（X：一…六/日/天，dowIso 1=周一…7=周日）。
     *
     * 旧实现只把「下周」当整体替换，`下周三` 会残留成 `2026-12-20三` 且日期按 7 天后算错；
     * bot 侧修正（偏差已记账）：先按「前缀+星期几」整体替换，按周一起算本周再平移。
     */
    fun weekIso(
        prefix: String,
        dowIso: Int,
        nowMs: Long,
        tz: TimeZone = TimeZone.currentSystemDefault(),
    ): String {
        val d = kotlinx.datetime.Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(tz).date
        val shiftWeeks = when (prefix) {
            "下周" -> 7
            "上周" -> -7
            else -> 0
        }
        val mondayOffset = d.dayOfWeek.isoDayNumber - 1
        val target = LocalDate.fromEpochDays(d.toEpochDays() - mondayOffset + shiftWeeks + (dowIso - 1))
        return pad(target.year, 4) + "-" + pad(target.monthNumber, 2) + "-" + pad(target.dayOfMonth, 2)
    }

    // ---------- 时间词与过期时间 ----------

    private val TIME_WORDS = arrayOf(
        "大后天", "后天", "明天", "明日", "今天", "今日", "昨天", "昨日", "前天",
        "下下周", "下周", "上周", "本周", "这周", "这星期", "上星期", "下星期",
        "下个月", "上个月", "这个月", "本月", "下月", "上月", "明年", "去年", "今年",
    )
    private val WEEK_RE = Regex("(?:周|星期)[一二三四五六日天]")
    private val WEEK_ONLY_RE = Regex("^(下|这|本|上)?(?:周|星期)([一二三四五六日天])$")

    /**
     * 句中是否带时间词（episode 判定用）：今天/明天/下周/周X/几号类日期短语/X月X日。
     * 命中返回该词，否则 ""。谓词表能认的词（如「生日」）由调用方先判，不进这里。
     */
    fun timeWordIn(sentence: String?): String {
        val t = text(sentence)
        if (t.isEmpty()) return ""
        for (w in TIME_WORDS) if (t.contains(w)) return w
        val wm = WEEK_RE.find(t)
        if (wm != null) return wm.value
        if (cnMonthDay(t, 2000).isNotEmpty()) return "月日"
        return ""
    }

    /**
     * 便签过期时间（until，毫秒）：解析「周五 / 下周X / 明天 / X月X日 / 2026-12-20」等，
     * 取所指日期当日结束（次日零点）。解析不出返回 0（不设过期）。
     */
    fun untilMs(raw: String?, nowMs: Long, tz: TimeZone = TimeZone.currentSystemDefault()): Long {
        var s = text(raw)
        if (s.isEmpty()) return 0
        for (p in arrayOf("记到", "到", "截止", "有效期到")) if (s.startsWith(p)) { s = jTrim(s.substring(p.length)); break }
        for (sf in arrayOf("之前", "以前", "为止", "前")) if (s.endsWith(sf)) { s = jTrim(s.substring(0, s.length - sf.length)); break }
        if (s.isEmpty()) return 0
        val wm = WEEK_ONLY_RE.matchEntire(s)
        val iso: String
        if (wm != null) {
            val p = wm.groupValues[1]
            val ch = wm.groupValues[2]
            val di = "一二三四五六".indexOf(ch) + 1
            val d = if (di == 0) 7 else di
            iso = weekIso(if (p.isEmpty()) "本周" else p + "周", d, nowMs, tz)
            if (p.isEmpty() && isoToMs(iso, tz) < isoToMs(msToIso(nowMs, tz), tz)) {
                return isoToMs(weekIso("下周", d, nowMs, tz), tz) + 86_400_000L
            }
        } else {
            iso = date(s, nowMs, tz)
        }
        if (iso.isEmpty()) return 0
        val ms = isoToMs(iso, tz)
        if (ms <= 0) return 0
        return ms + 86_400_000L
    }

    /**
     * 相对时间绝对化。支持：今天/昨天/前天/明天/后天/大后天/上周/这周/本周/下周/
     * 上个月/这个月/下个月/去年/今年/明年；已含 4 位年份或 MM-dd 的原样补全。
     * 解析不出返回 ""（不猜）。
     */
    fun date(raw: String?, nowMs: Long, tz: TimeZone = TimeZone.currentSystemDefault()): String {
        val t = text(raw)
        if (t.isEmpty()) return ""
        val now = kotlinx.datetime.Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(tz)
        val year = now.year
        val month = now.monthNumber
        val dayOfMonth = now.dayOfMonth

        val reFull = Regex("^\\d{4}-\\d{1,2}-\\d{1,2}$")
        if (reFull.matches(t)) {
            val p = t.split("-")
            return pad(p[0].toInt(), 4) + "-" + pad(p[1].toInt(), 2) + "-" + pad(p[2].toInt(), 2)
        }
        if (Regex("^\\d{1,2}-\\d{1,2}$").matches(t)) {
            val p = t.split("-")
            return pad(year, 4) + "-" + pad(p[0].toInt(), 2) + "-" + pad(p[1].toInt(), 2)
        }
        when (t) {
            "今天", "今日" -> return msToIso(nowMs, tz)
            "昨天", "昨日" -> return msToIso(shiftDays(nowMs, -1, tz), tz)
            "前天" -> return msToIso(shiftDays(nowMs, -2, tz), tz)
            "明天", "明日" -> return msToIso(shiftDays(nowMs, 1, tz), tz)
            "后天" -> return msToIso(shiftDays(nowMs, 2, tz), tz)
            "大后天" -> return msToIso(shiftDays(nowMs, 3, tz), tz)
            "上周", "上星期" -> return msToIso(shiftDays(nowMs, -7, tz), tz)
            "这周", "本周", "这星期" -> return msToIso(nowMs, tz)
            "下周", "下星期" -> return msToIso(shiftDays(nowMs, 7, tz), tz)
            // 月/年按 Calendar.add 语义：先把日钳到月末，再平移，否则 3-31 减一月会溢出到 3-03
            "上个月", "上月" -> return msToIso(shiftMonths(nowMs, -1, tz), tz)
            "这个月", "本月" -> return msToIso(nowMs, tz)
            "下个月", "下月" -> return msToIso(shiftMonths(nowMs, 1, tz), tz)
            "去年" -> return msToIso(shiftMonths(nowMs, -12, tz), tz)
            "今年" -> return msToIso(nowMs, tz)
            "明年" -> return msToIso(shiftMonths(nowMs, 12, tz), tz)
        }
        // 中文月日：三月十二 / 12月6日
        val cn = cnMonthDay(t, year)
        if (cn.isNotEmpty()) return cn
        return ""
    }

    /** 中文「X月Y日/号」→ ISO；解析不出返回 ""。 */
    fun cnMonthDay(t0: String, year: Int): String {
        val t = t0
        val mi = t.indexOf('月')
        if (mi <= 0) return ""
        var di = -1
        for (i in mi + 1 until t.length) {
            val ch = t[i]
            if (ch == '日' || ch == '号') { di = i; break }
        }
        // 「三月十二」这类省略「日」的写法：月后全是数字就当日子
        if (di < 0) di = t.length
        if (mi + 1 > di) return ""
        val month = cnInt(t.substring(0, mi))
        val day = cnInt(t.substring(mi + 1, di))
        if (month < 1 || month > 12 || day < 1 || day > 31) return ""
        return pad(year, 4) + "-" + pad(month, 2) + "-" + pad(day, 2)
    }

    /** 阿拉伯或中文数字（1-99）。 */
    fun cnInt(s: String?): Int {
        val t = text(s)
        if (t.isEmpty()) return -1
        t.toIntOrNull()?.let { return it }
        if (t == "十") return 10
        val ten = t.indexOf('十')
        if (ten < 0) return cnDigit(t)
        val hi = if (ten == 0) 1 else cnDigit(t.substring(0, ten))
        val lo = if (ten == t.length - 1) 0 else cnDigit(t.substring(ten + 1))
        if (hi < 0 || lo < 0) return -1
        return hi * 10 + lo
    }

    private fun cnDigit(s: String): Int {
        if (s.length != 1) return -1
        for (i in CN_NUM.indices) if (CN_NUM[i] == s) return i
        return -1
    }

    /** MM-dd（记忆.md 渲染用）。 */
    fun mmdd(ms: Long, tz: TimeZone = TimeZone.currentSystemDefault()): String {
        if (ms <= 0) return ""
        val d = kotlinx.datetime.Instant.fromEpochMilliseconds(ms).toLocalDateTime(tz).date
        return pad(d.monthNumber, 2) + "-" + pad(d.dayOfMonth, 2)
    }

    // ---------- 内部 ----------

    private fun pad(v: Int, width: Int): String = v.toString().padStart(width, '0')

    /**
     * 复刻 java.lang.String.trim()：只去掉 <= U+0020 的字符。
     * 不能用 Kotlin 的 trim()（按 Unicode 空白，会把全角空格 U+3000 也去掉），
     * 那会让「　妈妈」这类输入的实体名与旧库不一致。
     */
    private fun jTrim(s: String): String {
        var a = 0
        var b = s.length
        while (a < b && s[a] <= '\u0020') a++
        while (b > a && s[b - 1] <= '\u0020') b--
        return s.substring(a, b)
    }

    private fun shiftDays(nowMs: Long, days: Int, tz: TimeZone): Long {
        val d = kotlinx.datetime.Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(tz).date
        return LocalDate.fromEpochDays(d.toEpochDays() + days).atStartOfDayIn(tz).toEpochMilliseconds()
    }

    private fun shiftMonths(nowMs: Long, months: Int, tz: TimeZone): Long {
        val d = kotlinx.datetime.Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(tz).date
        var y = d.year
        var m = d.monthNumber + months
        while (m > 12) { m -= 12; y += 1 }
        while (m < 1) { m += 12; y -= 1 }
        val last = daysInMonth(y, m)
        val dayOfMonth = if (d.dayOfMonth > last) last else d.dayOfMonth
        return LocalDate(y, m, dayOfMonth).atStartOfDayIn(tz).toEpochMilliseconds()
    }

    private fun daysInMonth(y: Int, m: Int): Int = when (m) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        else -> if ((y % 4 == 0 && y % 100 != 0) || y % 400 == 0) 29 else 28
    }
}
