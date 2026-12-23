package com.pocketorca.bot.core.web

import com.pocketorca.bot.core.L

import com.pocketorca.bot.core.tools.ToolSpec
import com.pocketorca.bot.core.tools.schema
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * `web_search` 工具规格（模块 E）：归一 → 搜索 → 抓页打分 → 带引用素材块。
 *
 * 设计口径（1213 对账定稿）：
 *  - 公开工具名固定 `web_search`；`web_lookup` 只是技能 id/模块名；
 *  - query 归一在工具层确定性执行（4B 实测不会照描述只给「实体+属性」）；
 *  - 一切失败都返回人话，且明令不要编造（工具结果直接进模型上下文）。
 */
object WebSearchTool {

    const val NAME = "web_search"

    fun spec(
        search: WebSearchPort,
        fetch: PageFetchPort,
        diag: (String) -> Unit = {},
        now: () -> Long = { kotlinx.datetime.Clock.System.now().toEpochMilliseconds() },
    ): ToolSpec {
        val tool = WebLookupTool(search, fetch, now)
        return ToolSpec(
            name = NAME,
            description = L(
                "联网搜索。只用于需要实时或外部信息的问题（新闻、价格、天气、百科、评测）。" +
                    "query 必须是「实体 + 属性」的关键词，例如「重庆 火锅 推荐」「海康威视 2026 财报」；" +
                    "禁止传整句、禁止传问候语、不要带「帮我/请问」。查不到就如实说查不到，不要编。",
                "Web search. Only for questions needing real-time or external info (news, prices, weather, encyclopedia, reviews). " +
                    "query must be \"entity + attribute\" keywords, e.g. \"Chongqing hotpot recommended\"; " +
                    "never pass a full sentence or a greeting, and never add \"please help me\". If nothing is found, say so honestly — do not invent.",
            ),
            parameters = schema(
                mapOf(
                    "query" to ("string" to L("搜索关键词（实体 + 属性），例如：重庆 火锅 推荐","Search keywords (entity + attribute), e.g. Chongqing hotpot recommended")),
                ),
                listOf("query"),
            ),
        ) { args ->
            val raw = args.optString("query", "")
            val q = addYearIfTimeSensitive(normalize(raw), now())
            diag("web_search raw=${raw.take(60)} norm=${q.take(60)}")
            if (q.isEmpty()) {
                invalidMessage()
            } else {
                try {
                    tool.run(q).answerBlock
                } catch (e: WebLookupError) {
                    userMessage(e.code)
                } catch (t: Throwable) {
                    "搜索出问题了，已如实告诉你，不要编造结果。"
                }
            }
        }
    }

    /**
     * W1 时效型判定（任务书 §3① 规则表，const+测试钉住）：命中即视为时效查询。
     * 不可判的返回 false，走实体型现状行为。
     */
    fun isTimeSensitive(query: String): Boolean = TIME_WORDS.any { it in query }

    /** 时效型且归一后无年份 → 补当前年份（Clock 注入）；已有年份或非时效型原样返回。仍截 200。 */
    fun addYearIfTimeSensitive(query: String, nowMs: Long): String {
        if (query.isEmpty() || !isTimeSensitive(query)) return query
        if (YEAR_IN_QUERY.containsMatchIn(query)) return query
        // vc66（1220 真机）：长句不无脑补年份——「华为最新旗舰手机 多少钱」尾巴硬加 2026
        // 只会把长句变得更怪。只给关键词型短查询补年份：段数 >3、或句里带裸属性追问词
        //（多少钱/价格…）、或整体超过 16 字 → 原样发。
        val tokens = query.trim().split(' ', '\u3000', '\t', '\n').filter { it.isNotEmpty() }
        val bareAttr = BARE_ATTR_ANY.any { it in query }
        if (tokens.size > 3 || bareAttr || query.replace(" ", "").length > 16) return query
        val year = Instant.fromEpochMilliseconds(nowMs)
            .toLocalDateTime(TimeZone.currentSystemDefault()).year
        return query.plus(" $year").take(WebLimit.MAX_QUERY_CHARS).trim()
    }

    private val YEAR_IN_QUERY = Regex("20\\d{2}")

    /** vc66：裸属性追问词（无主语的价格类）——带这些的长查询不补年份。 */
    private val BARE_ATTR_ANY = listOf("多少钱", "价格多少", "什么价格")

    /** W1 时效词表（任务书 §3①；扩充须重测并更新 SPEC）。 */
    private val TIME_WORDS = listOf(
        "最新", "新闻", "利率", "价格", "今天", "现在", "天气",
    )

    /** 提问词黑名单（长词在前，避免「怎么」先吃掉「怎么样」）。 */
    private val QUESTION_WORDS = listOf(
        "帮我看看", "帮我查", "帮我搜", "帮我", "请问", "怎么样", "怎么", "有没有",
        "是什么", "什么是", "有什么", "哪个", "哪些", "能不能", "值不值", "推荐吗",
        "查一下", "搜一下", "查查", "搜搜", "一下", "吗",
    )

    /**
     * 确定性归一：全角→半角、去首尾空白/句末标点、去提问词、压空格、截 200 字。
     * 剥完不足 2 字则退回原句（不猜，交给引擎）；原句也空 → 返回空串。
     */
    fun normalize(raw: String): String {
        val original = halfWidth(raw).trim().trimEnd('？', '?', '。', '.', '！', '!', '，', ',', '；', ';').trim()
        if (original.isEmpty()) return ""
        var q = original
        for (w in QUESTION_WORDS) q = q.replace(w, " ")
        q = q.split(' ', '\u3000', '\t', '\n').filter { it.isNotEmpty() }.joinToString(" ")
        q = q.take(WebLimit.MAX_QUERY_CHARS).trim()
        return if (q.length < 2) original.take(WebLimit.MAX_QUERY_CHARS) else q
    }

    private fun halfWidth(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            sb.append(
                when {
                    c == '\u3000' -> ' '
                    c in '\uFF01'..'\uFF5E' -> (c.code - 0xFEE0).toChar()
                    else -> c
                }
            )
        }
        return sb.toString()
    }

    private fun invalidMessage(): String =
        "请提供要搜索的关键词（实体 + 属性），例如「重庆 火锅 推荐」。"

    fun userMessage(code: String): String = when (code) {
        WebErrors.SEARCH_BLOCKED -> "搜索暂时被限制，稍后再试。不要编造结果。"
        WebErrors.SEARCH_PARSE_FAILED -> "搜索出问题了，已如实告诉你，不要编造结果。"
        WebErrors.SEARCH_EMPTY -> "没搜到相关内容。不要编造结果。"
        WebErrors.SEARCH_UNAVAILABLE -> "连不上网或搜索服务不可用。"
        WebErrors.FETCH_ALL_FAILED -> "搜到了，但网页都打不开，也没拿到可用摘要。"
        WebErrors.INVALID_ARGUMENT -> invalidMessage()
        WebErrors.TIMEOUT -> "搜索超时，换个说法再试。"
        else -> "搜索没成功（$code）。"
    }
}
