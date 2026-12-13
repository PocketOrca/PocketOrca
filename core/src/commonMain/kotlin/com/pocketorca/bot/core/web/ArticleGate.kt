package com.pocketorca.bot.core.web

// vc36：抓取前的 URL 形态门禁。
//
// 1213 实测（25 条真实结果页，Bing 前 5 × 5 组查询）：抽到 ≥300 字正文只有 32%，
// 其中一类失败最冤——SERP 直接把「频道页/首页」排在前面（科技新闻 → cctv.com/tech/、
// thepaper.cn/channel_xxx、36kr.com/ 根路径）。这类页面正文 == 0，抓一次白烧 8s 超时，
// 还挤掉真正能抽的文章页。
//
// 判定只看 URL 形态（不发请求、不看内容）：明确是频道/首页 → 不抓，降级成摘要候选；
// 形态不认识 → 当文章抓（未知就试，不猜）。
//
// 纯逻辑：无 android.*、无 java.*，可在 commonTest 直接跑。

object ArticleGate {

    enum class Kind { ARTICLE, CHANNEL }

    /** 明确像文章页/未知 → true；明确是频道页/首页 → false。 */
    fun isLikelyArticle(url: String): Boolean = classify(url) == Kind.ARTICLE

    fun classify(raw: String): Kind {
        val path = pathOf(raw) ?: return Kind.CHANNEL
        if (path.isEmpty() || path == "/") return Kind.CHANNEL

        val lower = path.lowercase()

        // /channel_119908、/category/xxx、/search?…、/tag/… 这类结构页
        if (lower.contains("/channel") || lower.contains("/category")) return Kind.CHANNEL
        if (lower.startsWith("/search") || lower.startsWith("/tag/") || lower.startsWith("/list")) return Kind.CHANNEL

        // 以 / 结尾 = 目录/频道（36kr.com/、news.cctv.com/tech/）；日期目录另算
        if (lower.endsWith("/")) {
            val digits = lower.count { it in '0'..'9' }
            return if (digits >= 4) Kind.ARTICLE else Kind.CHANNEL
        }

        // 其余形态（/post、/a/931523259_…、/2026/12/13/xxx.html）一律当未知 → 抓。
        // 宁可白抓一次（8s 上限），也不误杀文章页。
        return Kind.ARTICLE
    }

    private val URL = Regex("^(https?)://([^/?#]+)(.*)$", RegexOption.IGNORE_CASE)

    /** 取 host 之后的路径（不含 query/fragment）。非法 URL 返回 null。 */
    fun pathOf(raw: String): String? {
        if (UrlGuard.host(raw) == null) return null
        val rest = URL.find(raw.trim())?.groupValues?.get(3) ?: return null
        val noQuery = rest.substringBefore('?').substringBefore('#')
        return if (noQuery.isEmpty()) "/" else noQuery
    }
}
