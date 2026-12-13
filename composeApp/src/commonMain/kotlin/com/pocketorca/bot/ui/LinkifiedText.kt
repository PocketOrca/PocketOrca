package com.pocketorca.bot.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.TextUnit

private val URL = Regex("""https?://[^\s，。；、）)】\]"'<>]+""")

/**
 * 助手正文里的 http(s) 链接变成可点（模块 E 验收：搜索来源能直接打开）。
 * 只处理已完成的正文；流式过程中仍走纯 Text，避免每 token 重建 AnnotatedString。
 */
@Composable
fun LinkifiedText(
    text: String,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    color: Color,
    style: TextStyle = TextStyle.Default,
) {
    val uriHandler = LocalUriHandler.current
    val annotated = remember(text, color) {
        buildAnnotatedString {
            var i = 0
            for (m in URL.findAll(text)) {
                append(text.substring(i, m.range.first))
                val url = m.value.trimEnd('.', ',', '，', '。', '；', ';', '、')
                withLink(
                    LinkAnnotation.Url(
                        url = url,
                        styles = TextLinkStyles(
                            style = SpanStyle(color = color, textDecoration = TextDecoration.Underline),
                        ),
                        linkInteractionListener = {
                            runCatching { uriHandler.openUri(url) }
                        },
                    ),
                ) { append(url) }
                i = m.range.first + url.length
            }
            if (i < text.length) append(text.substring(i))
        }
    }
    Text(annotated, fontSize = fontSize, lineHeight = lineHeight, style = style, color = color)
}
