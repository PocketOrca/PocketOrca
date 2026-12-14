package com.pocketorca.bot.core.web

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText

/**
 * 网页抓取（E-0）：Ktor GET → WebPageExtractor 抽正文。
 *
 * 失败一律返回 `body = null`（由 WebLookupTool 用搜索摘要兜底，不在这里抛）：
 *  - 非 2xx / 反爬 403 → null；
 *  - SSRF 校验不过（私网/环回/`.local`）→ null；
 *  - 异常/超时（外层 withTimeoutOrNull）→ null。
 *
 * vc36：403/406 换移动 UA 重试一次。1213 实测 25 条结果页里 403 有 5 条
 * （知乎/百度百科/notebookcheck），多为桌面 UA 被挡、移动端可读；403 响应很快，
 * 重试不会把 8s 抓取预算吃穿。
 */
class KtorPageFetcher(private val http: HttpClient) : PageFetchPort {

    override suspend fun fetch(url: String): FetchedPage {
        if (!UrlGuard.isAllowed(url)) return FetchedPage(url, null)
        val raw = get(url)
        if (raw.status !in 200..299 || raw.html == null) return FetchedPage(url, null, raw.status)
        val text = (
            // W3：klead 优先（Defuddle 血统，样板剔除更干净），抽不出回落旧 WebPageExtractor
            KleadExtractor.extractText(raw.html, url)
                ?: WebPageExtractor.extract(raw.html)
            ).takeIf { it.isNotBlank() }
        return FetchedPage(url, text, raw.status)
    }

    /** vc36：频道页 → 文章链接的一跳需要原始 HTML。 */
    override suspend fun fetchHtml(url: String): String? {
        if (!UrlGuard.isAllowed(url)) return null
        val raw = get(url)
        return if (raw.status in 200..299) raw.html else null
    }

    private data class Raw(val status: Int, val html: String?)

    /** 桌面 UA 先抓；403/406 换移动 UA 再抓一次（移动端多可读）。 */
    private suspend fun get(url: String): Raw {
        val first = get(url, DESKTOP_UA)
        if (first.status !in RETRY_STATUS || first.html != null) return first
        val second = get(url, MOBILE_UA)
        return if (second.html != null) second else first
    }

    private suspend fun get(url: String, ua: String): Raw {
        return try {
            val resp = http.get(url) {
                header("User-Agent", ua)
                header("Accept-Language", "zh-CN,zh;q=0.9")
                header("Accept", "text/html,application/xhtml+xml")
            }
            val status = resp.status.value
            if (status !in 200..299) return Raw(status, null)
            val html = resp.bodyAsText()
            Raw(status, if (html.length > WebLimit.MAX_HTML_CHARS) html.take(WebLimit.MAX_HTML_CHARS) else html)
        } catch (t: Throwable) {
            Raw(0, null)
        }
    }

    private companion object {
        /** 桌面 UA 被反爬挡下时值得换移动 UA 再试一次的状态码。 */
        val RETRY_STATUS = setOf(403, 406)

        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0 Safari/537.36"

        const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; SM-S931U) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    }
}
