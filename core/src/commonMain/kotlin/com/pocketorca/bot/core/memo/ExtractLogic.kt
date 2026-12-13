package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import kotlinx.datetime.TimeZone

/**
 * BC-2d：`memo/ExtractLogic.java`（271 行）的 Kotlin 平移，行为等价是唯一目标。
 *
 * 本类只做「提示词 → 解析 → 清洗」，纯函数、零平台依赖。
 * 落库与网络分别交给 MemoStore.addProposals / ExtractClient（B/C/D 组）。
 *
 * 红线（BRIEF §3.4，原样保留）：解析失败必须显式报错，禁止静默返回空数组——否则「没抽到」
 * 与「模型胡说」在界面上无法区分，「自动积累」就成了不可验证的猜测。
 */
object ExtractLogic {

    /** 抽取器 system：身份 + 输出契约。字段说明与 few-shot 放在 user 侧（vc238 实测口径）。 */
    const val SYS = "你是信息抽取器。只从用户的发言里抽取值得长期记住的事实，" +
        "输出一个 JSON 数组，不要解释、不要代码围栏。"

    /** user+reply 合计超此长度时截断（保头保尾丢中间）。 */
    const val MAX_INPUT_CHARS = 2000
    const val HEAD_CHARS = 1200
    const val TAIL_CHARS = 800

    /** 单条值上限（与 MemoLogic.MAX_ENTRY_CHARS 同量级，proposal 行不撑爆注入预算）。 */
    const val MAX_VAL_CHARS = 40

    /** 低于此置信度直接丢弃（BRIEF：conf<0.3 丢弃）。 */
    const val MIN_CONF = 0.3

    /** 模型没给 conf 时的缺省值（记成「试探」，不记成「确定」）。 */
    const val DEFAULT_CONF = 0.6

    /** 相对时间词（长词在前：大后天 必须先于 后天 命中）。与旧 Java 逐字同序。 */
    private val WEEK_PREFIX = arrayOf("下周", "这周", "本周", "上周")

    private val WEEKDAYS = listOf("一" to 1, "二" to 2, "三" to 3, "四" to 4, "五" to 5, "六" to 6, "日" to 7, "天" to 7)

    private val REL = arrayOf(
        "大后天", "下个月", "上个月", "下个月", "上周", "下周", "前天", "后天",
        "昨天", "明天", "今天", "去年", "今年", "明年"
    )

    /* ---------------- 数据结构 ---------------- */

    class Row(
        ent: String?,
        pred: String?,
        val0: String?,
        cat: String?,
        @JvmField val conf: Double,
    ) {
        val ent: String = ent ?: ""
        val pred: String = pred ?: ""
        val value: String = val0 ?: ""
        val cat: String = cat ?: ""
    }

    /** 解析结果：rows 可能为空且 error 非空（=解析失败，必须上抛）。 */
    class Parse(
        rows: List<Row>?,
        @JvmField val dropped: Int,
        error: String?,
    ) {
        val rows: List<Row> = rows ?: emptyList()
        val error: String = error ?: ""

        fun failed(): Boolean = error.isNotEmpty()
    }

    /* ---------------- 提示词 ---------------- */

    /** 输入截断：user+reply 合计 > MAX_INPUT_CHARS 时保头保尾、丢中间。 */
    fun clipInput(userText: String?, replyText: String?): String {
        val u = (userText ?: "").jtrim()
        val r = (replyText ?: "").jtrim()
        val all = "【用户】" + u + "\n【助手】" + r
        if (all.length <= MAX_INPUT_CHARS) return all
        return all.substring(0, HEAD_CHARS) + "\n…（中略）…\n" + all.substring(all.length - TAIL_CHARS)
    }

    /** 抽取 prompt：固定规则 + 3 个 few-shot（1 正 2 负）+ 本轮对话。 */
    fun buildPrompt(userText: String?, replyText: String?, today: String?): String {
        val d = (today ?: "").jtrim()
        val sb = StringBuilder(1200)
        sb.append("今天日期：").append(d).append("\n\n")
        sb.append("把下面这段对话里值得长期记住的事实抽出来，输出 JSON 数组，每项形如\n")
        sb.append("{\"ent\":\"实体\",\"pred\":\"属性\",\"val\":\"值\",\"cat\":\"身份|偏好|计划|事实\",\"conf\":0到1之间的小数}\n")
        sb.append("规则：只记用户自己的身份、偏好、计划和事实；助手的话一律不是事实来源；")
        sb.append("用户的寒暄（你好/收工/好/嗯）、提问、感叹、任务指令（如“先把XX完善”）、系统通知和测试消息一律不记；")
        sb.append("拿不准的宁可不抽，输出 []；\n\n")
        sb.append("示例一：\n用户：我养了一只叫豆豆的猫\n")
        sb.append("输出：[{\"ent\":\"我\",\"pred\":\"宠物\",\"val\":\"猫，叫豆豆\",\"cat\":\"事实\",\"conf\":0.9}]\n")
        sb.append("示例二：\n用户：帮我看看现在几点\n输出：[]\n")
        sb.append("示例三：\n用户：先把便签记忆系统完善\n助手：好。\n输出：[]\n\n")
        sb.append("对话：\n").append(clipInput(userText, replyText)).append("\n\n输出：")
        return sb.toString()
    }

    /* ---------------- 解析 ---------------- */

    /** 去掉 ```json … ``` 围栏（模型最常见的输出包装）。 */
    fun stripFence(s: String?): String {
        if (s == null) return ""
        val t = s.replace("```JSON", "```").replace("```json", "```").replace("```", " ")
        return t.jtrim()
    }

    /**
     * 解析模型回复。约定：先剥围栏，再取首个 '[' 到末个 ']'；单项缺 ent/pred/val
     * 或 conf<MIN_CONF 记为 dropped；整段不是合法 JSON 数组 → error（必须上抛）。
     */
    fun parse(content: String?): Parse {
        if (content == null) return Parse(null, 0, "空回复")
        val s = stripFence(content).jtrim()
        if (s.isEmpty()) return Parse(null, 0, "空回复")
        val a = s.indexOf('[')
        val b = s.lastIndexOf(']')
        if (a < 0) return Parse(null, 0, "回复里没有 JSON 数组")
        val arrText: String
        if (b > a) {
            arrText = s.substring(a, b + 1)
        } else {
            // vc245: 有 [ 无 ] = 疑似 max_tokens 截断（实测 finish=length）。从尾部回溯
            // 最后一个完整 '}' 抢救已完整条目，尾部残条丢弃。救不出任何条目才报错。
            arrText = salvageTruncated(s, a)
                ?: return Parse(null, 0, "回复疑似被截断且抢救不出完整条目（max_tokens 不足或模型跑偏）")
        }
        val arr = try {
            parseJson(arrText) as? JArr
        } catch (t: Throwable) {
            null
        } ?: return Parse(null, 0, jsonError())

        val rows = ArrayList<Row>()
        var dropped = 0
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i)
            if (o == null) { dropped++; continue }
            val ent = str(o, "ent")
            val pred = str(o, "pred")
            val v = str(o, "val")
            val cat = str(o, "cat")
            if (v.isEmpty() || (ent.isEmpty() && pred.isEmpty())) { dropped++; continue }
            var conf = confOf(o)
            if (conf.isNaN() || conf < MIN_CONF) { dropped++; continue }
            if (conf > 1.0) conf = 1.0
            rows.add(Row(ent, pred, v, cat, conf))
        }
        return Parse(rows, dropped, "")
    }

    /**
     * vc245: 截断抢救。输入含 '['（下标 a）但无 ']'。从尾往头找最后一个能与之配平的 '}'，
     * 截取 [a..p] 并补 ']'。要求各 '{' 与 '}' 数量配平——宽松处理：从尾扫到头，遇 '}'，
     * 该候选能被 JSON 数组接受即成功。
     */
    fun salvageTruncated(s: String, a: Int): String? {
        for (p in s.length - 1 downTo a + 1) {
            if (s[p] != '}') continue
            val cand = s.substring(a, p + 1) + "]"
            var open = 0
            var close = 0
            for (c in cand) {
                if (c == '{') open++ else if (c == '}') close++
            }
            if (open == 0 || open != close) continue
            try {
                if (parseJson(cand) is JArr) return cand
            } catch (ignored: Throwable) {
                // 继续回溯
            }
        }
        return null
    }

    /**
     * 旧实现是 `"JSON 解析失败: " + t.getClass().getSimpleName()`，异常类名来自 org.json
     * (JSONException) 无法在 common 层复刻；按台账记为偏差，改为稳定前缀。
     */
    private fun jsonError(): String = "JSON 解析失败: JsonParseException"

    private fun str(o: JObj, key: String): String {
        val v = try {
            o.opt(key)
        } catch (t: Throwable) {
            return ""
        }
        return if (v is String) v.jtrim() else ""
    }

    private fun confOf(o: JObj): Double {
        try {
            val v = o.opt("conf")
            if (v is Number) return v.toDouble()
            if (v is String) {
                val t = v.jtrim()
                if (t.isEmpty()) return DEFAULT_CONF
                return try {
                    t.toDouble()
                } catch (t2: Throwable) {
                    DEFAULT_CONF
                }
            }
        } catch (ignored: Throwable) {
            // 与旧实现一致：读不到就用缺省
        }
        return DEFAULT_CONF
    }

    /* ---------------- 清洗 ---------------- */

    /** 相对时间词绝对化（ISO 日期按 nowMs 所在时区换算）。 */
    fun absolutize(value: String?, nowMs: Long, tz: TimeZone = TimeZone.currentSystemDefault()): String {
        var v = value ?: ""
        // 「下周X/这周X/本周X/上周X」必须整体替换（旧实现只换「下周」→ 残留「三」且日期错，
        // bot 侧修正，见 Norm.weekIso 注释与 docs/FIX-1213-MEMORY.md）。
        for (p in WEEK_PREFIX) {
            if (v.indexOf(p) < 0) continue
            for ((ch, dow) in WEEKDAYS) {
                val w = p + ch
                if (v.indexOf(w) >= 0) v = v.replace(w, Norm.weekIso(p, dow, nowMs, tz))
            }
        }
        for (w in REL) {
            if (v.indexOf(w) < 0) continue
            val iso = Norm.date(w, nowMs, tz)
            if (iso.isNotEmpty()) v = v.replace(w, iso)
        }
        return v
    }

    /** 类别归一：只允许 身份/偏好/计划/事实（其它一律 事实）。 */
    fun catOf(cat: String?): String {
        val c = (cat ?: "").jtrim()
        if (c == "身份" || c == "profile" || c == "个人") return "身份"
        if (c == "偏好" || c == "pref" || c == "喜欢") return "偏好"
        if (c == "计划" || c == "plan" || c == "安排") return "计划"
        return "事实"
    }

    /** 归一 + 时间绝对化 + 截断；ent/pred 缺失时从 val 反推（与规则写入同口径）。 */
    fun clean(raw: List<Row>?, nowMs: Long, tz: TimeZone = TimeZone.currentSystemDefault()): List<Row> {
        val out = ArrayList<Row>()
        if (raw == null) return out
        for (r in raw) {
            var v = absolutize(Norm.text(r.value), nowMs, tz)
            v = MemoLogic.clipChars(v, MAX_VAL_CHARS)
            if (v.isEmpty()) continue
            var ent = Norm.entity(r.ent)
            if (ent.isEmpty()) ent = Norm.entityIn(v)
            if (ent.isEmpty()) ent = "我"
            var pred = Norm.predicate(r.pred)
            if (pred.isEmpty()) pred = Norm.predicateIn(v)
            val cat = catOf(r.cat)
            if (pred.isEmpty()) pred = cat
            out.add(Row(ent, pred, v, cat, r.conf))
        }
        return out
    }

    /* ---------------- 提案行 ---------------- */

    /** 提案行：与规则写入同格式，尾部追加 conf，采纳时可剥掉。 */
    fun toLine(r: Row, mmdd: String?): String {
        val base = MemoLogic.formatEntry(r.cat, mmdd, r.value, "llm")
        return base + " conf=" + confStr(r.conf)
    }

    /** `String.format(Locale.US, "%.2f", c)` 的 HALF_UP 复刻。 */
    fun confStr(c: Double): String {
        if (c.isNaN() || c.isInfinite()) return if (c.isNaN()) "NaN" else "Infinity"
        val neg = c < 0
        val abs = if (neg) -c else c
        // 必须 HALF_UP：kotlin.math.round 是 rint（.5 进位到偶数），0.125→0.12 就错了。
        val scaled = kotlin.math.floor(abs * 100.0 + 0.5).toLong()
        val whole = scaled / 100
        val frac = (scaled % 100).toInt()
        val sb = StringBuilder()
        if (neg) sb.append('-')
        sb.append(whole)
        sb.append('.')
        if (frac < 10) sb.append('0')
        sb.append(frac)
        return sb.toString()
    }

    /** 去掉 toLine 追加的 conf 尾巴（采纳写库前调用，别把调试信息写进事实值）。 */
    fun stripConf(body: String?): String {
        val s = (body ?: "").jtrim()
        val i = s.lastIndexOf(" conf=")
        if (i < 0) return s
        val tail = s.substring(i + 6).jtrim()
        if (tail.isEmpty()) return s.substring(0, i).jtrim()
        if (!CONF_TAIL.matches(tail)) return s
        return s.substring(0, i).jtrim()
    }

    private val CONF_TAIL = Regex("[0-9]+(\\.[0-9]+)?")
}
