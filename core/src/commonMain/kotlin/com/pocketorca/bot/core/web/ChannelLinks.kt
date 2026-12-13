package com.pocketorca.bot.core.web

// vc36：频道页 → 文章链接的一跳抽取。
//
// 1213 实测：泛查询（「科技新闻」）SERP 前 5 条全是频道页/首页，抽取正文恒 0。
// 但这些频道页的静态 HTML 里就有文章链接（cctv 2 条、澎湃 24 条、科技日报 73 条；
// 36kr 是 JS 渲染，抽到 0 条——抽不到就不抽，不猜）。取链接属于纯文本处理，
// 抓哪些页、抓多少由 WebLookupTool 决定。
//
// 纯逻辑：无网络、无 android.*、无 java.*，commonTest 可直接跑。

object ChannelLinks {

    data class Link(val url: String, val title: String)

    private val ANCHOR = Regex("(?is)<a\\s[^>]*href=[\"']([^\"']+)[\"'][^>]*>(.*?)</a>")
    private val DROP = Regex("(?is)<(script|style|noscript|svg|template)[^>]*>.*?</\\1>")
    private val TAG = Regex("(?s)<[^>]+>")
    private val WS = Regex("[ \\t\\u00a0\\u3000]+")

    /** 像文章 URL：带 5 位以上数字、/article、或者 .html/.shtml 结尾。 */
    private val ARTICLE_HINT = Regex("\\d{5,}|/article|\\.s?html?($|[?#])", RegexOption.IGNORE_CASE)

    /**
     * 从频道页 HTML 里挑文章链接：同域、标题像样、URL 像文章、去重、限条数。
     * baseUrl 用频道页自身，用于解析相对路径与同域判断。
     */
    fun extract(html: String, baseUrl: String, limit: Int): List<Link> {
        if (html.isEmpty() || limit <= 0) return emptyList()
        val baseHost = UrlGuard.host(baseUrl) ?: return emptyList()
        val scheme = baseUrl.trim().substringBefore("://", "https")
        val body = DROP.replace(html, " ")

        val out = ArrayList<Link>(limit)
        val seen = HashSet<String>()
        for (m in ANCHOR.findAll(body)) {
            if (out.size >= limit) break
            val href = m.groupValues[1].trim()
            val title = WS.replace(TAG.replace(m.groupValues[2], " "), " ").trim()
            if (title.length !in 8..80) continue
            if (!ARTICLE_HINT.containsMatchIn(href)) continue
            val url = resolve(href, scheme, baseHost) ?: continue
            if (UrlGuard.host(url) != baseHost) continue
            if (!ArticleGate.isLikelyArticle(url)) continue
            if (!seen.add(url)) continue
            out += Link(url, title)
        }
        return out
    }

    private fun resolve(href: String, scheme: String, host: String): String? {
        if (href.isEmpty()) return null
        val lower = href.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("#") || lower.startsWith("mailto:")) return null
        val url = when {
            lower.startsWith("http://") || lower.startsWith("https://") -> href
            href.startsWith("//") -> "$scheme:$href"
            href.startsWith("/") -> "$scheme://$host$href"
            else -> return null
        }
        return if (UrlGuard.isAllowed(url)) url else null
    }
}
