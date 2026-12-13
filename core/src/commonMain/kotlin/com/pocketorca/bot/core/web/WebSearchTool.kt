package com.pocketorca.bot.core.web

import com.pocketorca.bot.core.tools.ToolSpec
import com.pocketorca.bot.core.tools.schema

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
    ): ToolSpec {
        val tool = WebLookupTool(search, fetch)
        return ToolSpec(
            name = NAME,
            description = "联网搜索。只用于需要实时或外部信息的问题（新闻、价格、天气、百科、评测）。" +
                "query 必须是「实体 + 属性」的关键词，例如「重庆 火锅 推荐」「海康威视 2026 财报」；" +
                "禁止传整句、禁止传问候语、不要带「帮我/请问」。查不到就如实说查不到，不要编。",
            parameters = schema(
                mapOf(
                    "query" to ("string" to "搜索关键词（实体 + 属性），例如：重庆 火锅 推荐"),
                ),
                listOf("query"),
            ),
        ) { args ->
            val raw = args.optString("query", "")
            val q = normalize(raw)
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
