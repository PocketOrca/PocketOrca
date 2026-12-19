package com.pocketorca.bot.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.TextUnit
import com.pocketorca.bot.core.CitationSource

private val URL = Regex("""https?://[^\s，。；、）)】\]"'<>]+""")
/** 正文角标：[1]..[99]。是否可点由调用方给的来源表决定（编造编号不可点，任务书红线）。 */
private val REF = Regex("""\[(\d{1,2})]""")

/** 正文里的一个可渲染记号（URL 或 [n] 角标）；[end] 是原文里该记号结束后的下标（不含）。 */
internal data class CiteMark(val start: Int, val end: Int, val refNo: Int?, val url: String?)

/**
 * vc62：扫描正文里的 URL 与 [n] 记号（纯函数，供单测钉死 end 覆盖完整记号）。
 * 旧实现用 `payload.length - 4` 算 [n] 的消耗长度（少算 2 个括号）→ 渲染成 `[1]1]`（真机实测）。
 */
internal fun scanCiteMarks(text: String): List<CiteMark> {
    val marks = ArrayList<CiteMark>()
    URL.findAll(text).forEach { m ->
        val url = m.value.trimEnd('.', ',', '，', '。', '；', ';', '、')
        if (url.isNotEmpty()) marks.add(CiteMark(m.range.first, m.range.first + url.length, null, url))
    }
    REF.findAll(text).forEach { m ->
        val no = m.groupValues[1].toIntOrNull() ?: 0
        marks.add(CiteMark(m.range.first, m.range.last + 1, no, null))
    }
    return marks.sortedBy { it.start }
}

/**
 * UI 批次 2（1218）§3：带引用来源表的助手正文渲染。
 * - [n] 命中来源表 → 可点角标（onCite 弹卡片）；超范围/无表 → 普通文本降级；
 * - URL linkify 沿用 LinkifiedText 口径（模型文末「来源：」列表照常可点，与映射并存）。
 * 记偏差：联网引用消息不做 markdown 渲染（走本函数），普通消息走 MarkdownBodyCompat——
 * markdown 内嵌自定义 inline content 在 0.38.1 需要动 components 管线，本批不做。
 */
@Composable
fun CitationText(
    text: String,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    color: Color,
    sources: List<CitationSource>,
    onCite: (CitationSource) -> Unit,
    style: TextStyle = TextStyle.Default,
) {
    val uriHandler = LocalUriHandler.current
    val annotated = remember(text, color, sources) {
        val valid = sources.associateBy { it.no }
        buildAnnotatedString {
            // 统一扫描 URL 与 [n]，谁先出现先处理谁（vc62：用 scanCiteMarks 的 end 推进下标）
            val marks = scanCiteMarks(text)
            var pos = 0
            for (mk in marks) {
                if (mk.start < pos) continue
                if (mk.start > pos) append(text.substring(pos, mk.start))
                val url = mk.url
                if (url != null) {
                    withLink(
                        LinkAnnotation.Url(
                            url = url,
                            styles = TextLinkStyles(
                                style = SpanStyle(color = color, textDecoration = TextDecoration.Underline),
                            ),
                            linkInteractionListener = { runCatching { uriHandler.openUri(url) } },
                        ),
                    ) { append(url) }
                } else {
                    val no = mk.refNo ?: 0
                    val src = valid[no]
                    if (src == null) {
                        // 编造编号 / 超范围：按普通文本显示（任务书 §3 红线）
                        append(text.substring(mk.start, mk.end))
                    } else {
                        withLink(
                            LinkAnnotation.Clickable(
                                tag = "cite-$no",
                                styles = TextLinkStyles(
                                    style = SpanStyle(color = color, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                                ),
                                linkInteractionListener = { onCite(src) },
                            ),
                        ) { append("[$no]") }
                    }
                }
                pos = mk.end
            }
            if (pos < text.length) append(text.substring(pos))
        }
    }
    Text(annotated, fontSize = fontSize, lineHeight = lineHeight, style = style, color = color)
}
