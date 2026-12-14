package com.pocketorca.bot.core.web

// web_lookup 纯逻辑层：不依赖网络、不依赖 JSON、不依赖平台 API（commonMain 可编译，CI 门禁 grep android. = 0）。
// 规格见 ~/PocketOrca-bot-WEBLOOKUP-SPEC-1213.md

/** 搜索到的一条命中（来自类 SearXNG 服务）。 */
data class SearchHit(val title: String, val url: String, val snippet: String)

/** 抓取结果；body 为空表示抓取失败，调用方用 snippet 兜底。 */
data class FetchedPage(val url: String, val body: String?, val httpStatus: Int = 0)

/** 一条入选的素材。 */
data class Source(
    val title: String,
    val url: String,
    val excerpt: String,
    val fromSnippet: Boolean,
    val score: Double,
)

/** 工具产出：answerBlock 直接交给模型写最终回复。 */
data class WebLookupResult(
    val sources: List<Source>,
    val answerBlock: String,
    val failedFetches: Int,
    val truncated: Boolean,
    /** 被域名黑名单剔除的条数（E-7）。 */
    val filtered: Int = 0,
)

object WebLimit {
    const val MAX_QUERY_CHARS = 200
    const val MAX_URL_CHARS = 8_192
    const val MAX_HTML_CHARS = 500_000
    const val SEARCH_LIMIT = 6
    const val KEEP = 3
    /** vc36：正文条目上限。450 字喂给模型等于摘要（实测失败体感来源），放到 1800。 */
    const val EXCERPT_CHARS = 1_800
    /** vc36：摘要兜底条目仍只截 450 字（摘要本来就没正文）。 */
    const val SNIPPET_CHARS = 450
    /** vc36：素材块总预算；W4 扩到 10000（5×1800 + 标题头 ≈ 9.3K，留余量；上下文窗口跟随模型）。 */
    const val BLOCK_BUDGET = 10_000
    const val MIN_SCORE = 0.25
    const val FETCH_CONCURRENCY = 4
    const val FETCH_TIMEOUT_MS = 8_000
    /** vc36：SERP 全是频道页时的一跳扩展——看几个频道页、取几条文章链接、总预算。 */
    const val EXPAND_CHANNELS = 2
    const val EXPAND_LINKS = 3
    const val EXPAND_TIMEOUT_MS = 9_000
    const val SEARCH_TIMEOUT_MS = 8_000
    const val MAX_REDIRECTS = 3
    /** W2 web_research：扇出上限 / 总超时 / 合并保留条数（KEEP 3→5、预算 6000→10000 属 W4，任务书 v3 §4）。 */
    const val RESEARCH_MAX_QUERIES = 3
    const val RESEARCH_TOTAL_MS = 15_000
    const val RESEARCH_KEEP = 5
    /** W2 open_url：单页正文上限（与 BLOCK_BUDGET 同量级，超出截断并标注）。 */
    const val OPEN_URL_CHARS = 6_000
}

class WebLookupError(val code: String, message: String) : IllegalArgumentException(message)

object WebErrors {
    const val INVALID_ARGUMENT = "INVALID_ARGUMENT"
    const val SEARCH_UNAVAILABLE = "SEARCH_UNAVAILABLE"
    const val SEARCH_EMPTY = "SEARCH_EMPTY"
    const val SEARCH_BLOCKED = "SEARCH_BLOCKED"
    const val SEARCH_PARSE_FAILED = "SEARCH_PARSE_FAILED"
    const val FETCH_ALL_FAILED = "FETCH_ALL_FAILED"
    const val TIMEOUT = "TIMEOUT"
}
