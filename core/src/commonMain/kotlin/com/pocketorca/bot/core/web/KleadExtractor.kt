package com.pocketorca.bot.core.web

import com.prof18.klead.Klead
import com.prof18.klead.KleadOptions
import com.prof18.klead.KleadOutput

/**
 * W3：klead（com.prof18:klead:1.0.2，Apache-2.0）封装——替代手写 WebPageExtractor 的正文抽取段。
 *
 * 输出 markdown 转纯文本（klead 只留正文，标题/导航/页脚样板已被剔除）。
 * 抽不出正文（JS 壳/登录墙/首页）→ null，调用方回落摘要（与 WebPageExtractor 的空结果语义一致）。
 */
object KleadExtractor {

    /** html→纯文本正文；不足 [minChars] 视为抽取失败返回 null。 */
    suspend fun extractText(html: String, url: String, minChars: Int = 200): String? {
        return try {
            val result = Klead.parseHtml(
                html = html,
                url = url,
                options = KleadOptions(outputs = setOf(KleadOutput.MARKDOWN)),
            )
            val md = result.content.markdown ?: return null
            val text = md
                .replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), " ")   // 图片
                .replace(Regex("\\[([^\\]]*)]\\([^)]*\\)"), "$1") // 链接只留文字
                .replace(Regex("[#>*`\\r]"), " ")
                .replace(Regex("\\n{2,}"), "\n")
                .replace(Regex("[ \\t]{2,}"), " ")
                .trim()
            if (text.length < minChars) null else text
        } catch (_: Throwable) {
            null
        }
    }
}
