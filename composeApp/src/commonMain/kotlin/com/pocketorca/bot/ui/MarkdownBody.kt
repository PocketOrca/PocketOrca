package com.pocketorca.bot.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownColor
import com.mikepenz.markdown.m3.markdownTypography

/**
 * UI 批次 2（1218）§1：助手消息收流完成后的 markdown 渲染。
 * 锁 0.38.1（aar-metadata minCompileSdk=1 实核；dex 引用只含 Updater.constructor-impl/
 * set-impl，Compose 1.9.3 均在）——0.40.x+ 与 runtime 方法签名不匹配，禁升。
 * 流式阶段不进来（vc15 吐字泵 + 纯 Text，逐 token 重解析=每帧闪，历史实锤）。
 * 图片节点不接（无 coil3 依赖，NoOp transformer 占位）。
 */
@Composable
fun MarkdownBodyCompat(
    text: String,
    fontSp: Int,
    textColor: Color,
) {
    val body = TextStyle(
        fontSize = fontSp.sp,
        lineHeight = (fontSp * 1.5f).sp,
        color = textColor,
    )
    // 标题紧凑化：不按 Material display/headline 大字号走（消息气泡里会爆行高）
    fun h(scale: Int) = body.copy(
        fontSize = (fontSp + scale).sp,
        lineHeight = ((fontSp + scale) * 1.4f).sp,
        fontWeight = FontWeight.Bold,
    )
    Markdown(
        text,
        colors = markdownColor(text = textColor),
        typography = markdownTypography(
            h1 = h(4), h2 = h(3), h3 = h(2), h4 = h(1), h5 = h(0), h6 = h(0),
            text = body,
            paragraph = body,
            ordered = body,
            bullet = body,
            list = body,
            quote = body.copy(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic),
            code = body.copy(fontFamily = FontFamily.Monospace, fontSize = (fontSp - 1).sp),
            inlineCode = body.copy(fontFamily = FontFamily.Monospace, fontSize = (fontSp - 1).sp),
            table = body,
            textLink = TextLinkStyles(
                style = SpanStyle(color = textColor, textDecoration = TextDecoration.Underline),
            ),
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}
