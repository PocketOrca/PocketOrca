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
            // 统一扫描 URL 与 [n]，谁先出现先处理谁
            val marks = buildList {
                URL.findAll(text).forEach { add(it.range.first to ("url:" + it.value)) }
                REF.findAll(text).forEach { add(it.range.first to ("ref:" + it.groupValues[1])) }
            }.sortedBy { (off, _) -> off }
            var pos = 0
            while (pos < text.length) {
                val next = marks.firstOrNull { (off, _) -> off >= pos }
                if (next == null) {
                    append(text.substring(pos))
                    break
                }
                val (start0, payload) = next
                if (start0 > pos) append(text.substring(pos, start0))
                if (payload.startsWith("url:")) {
                    val url = payload.removePrefix("url:").trimEnd('.', ',', '，', '。', '；', ';', '、')
                    withLink(
                        LinkAnnotation.Url(
                            url = url,
                            styles = TextLinkStyles(
                                style = SpanStyle(color = color, textDecoration = TextDecoration.Underline),
                            ),
                            linkInteractionListener = { runCatching { uriHandler.openUri(url) } },
                        ),
                    ) { append(url) }
                    pos = start0 + url.length
                } else {
                    val no = payload.removePrefix("ref:").toIntOrNull() ?: 0
                    val src = valid[no]
                    val consumed = payload.length - 4
                    if (src == null) {
                        // 编造编号 / 超范围：按普通文本显示（任务书 §3 红线）
                        append(text.substring(start0, start0 + consumed))
                        pos = start0 + consumed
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
                        pos = start0 + consumed
                    }
                }
            }
        }
    }
    Text(annotated, fontSize = fontSize, lineHeight = lineHeight, style = style, color = color)
}
