package com.pocketorca.bot.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * 毛玻璃基座：
 * - [AuroraBackground]：主题色极光渐变团（自带 blur + 极慢漂移，全局动态的底噪）。
 * - [Modifier.glassSurface]：iOS 式半透明面板（含高光描边）。开 glass 时用，关掉退回实心 surface。
 */

@Composable
fun isDarkScheme(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

@Composable
fun Modifier.glassSurface(
    glass: Boolean = true,
    shape: Shape = RoundedCornerShape(20.dp),
    tint: Color = Color.Unspecified,
): Modifier {
    if (!glass) {
        val solid = if (tint == Color.Unspecified) MaterialTheme.colorScheme.surface else tint
        return this.background(solid, shape)
    }
    val dark = isDarkScheme()
    val base = if (tint == Color.Unspecified) MaterialTheme.colorScheme.surface else tint
    val alpha = if (dark) 0.62f else 0.68f
    val overlay = if (dark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.55f)
    val stroke = if (dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.75f)
    return this
        .background(base.copy(alpha = alpha), shape)
        .background(overlay, shape)
        .border(1.dp, stroke, shape)
}

/**
 * 背景分发（Settings.bgStyle）：
 * - solid：纯色（主题推导的 background，已带主题色倾向）
 * - effect：纯色 + 主题色特效（呼吸光晕 + 上浮粒子，默认）
 * - aurora：旧极光光斑
 */
@Composable
fun ThemeBackground(style: String) {
    when (style) {
        "solid" -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        "aurora" -> AuroraBackground(enabled = true)
        else -> EffectBackground()
    }
}

/** 纯色底 + 主题色特效：两团呼吸光晕（主题主色/次色）+ 缓慢上浮的粒子。 */
@Composable
fun EffectBackground() {
    val bg = MaterialTheme.colorScheme.background
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val dark = isDarkScheme()
    val t by rememberInfiniteTransition(label = "bgefx").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 36_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "bgt",
    )
    val breath = 0.5f + 0.5f * sin(t * 2f * PI.toFloat())
    val glow1 = if (dark) 0.20f else 0.14f
    val glow2 = if (dark) 0.14f else 0.10f

    Canvas(Modifier.fillMaxSize().background(bg)) {
        val w = size.width
        val h = size.height

        // 右上主色光晕（呼吸）
        drawRect(
            Brush.radialGradient(
                colors = listOf(primary.copy(alpha = glow1 * (0.65f + 0.35f * breath)), Color.Transparent),
                center = Offset(w * 0.86f, h * 0.02f),
                radius = w * 1.05f,
            ),
        )
        // 左下副色光晕（反向呼吸）
        drawRect(
            Brush.radialGradient(
                colors = listOf(secondary.copy(alpha = glow2 * (0.65f + 0.35f * (1f - breath))), Color.Transparent),
                center = Offset(w * 0.05f, h * 0.92f),
                radius = w * 0.95f,
            ),
        )

        // 上浮粒子：确定性伪随机分布，循环上升
        val n = 18
        for (i in 0 until n) {
            val rx = ((i * 7919 + 131) % 1000) / 1000f
            val base = ((i * 104729 + 41) % 1000) / 1000f
            val speed = 0.55f + rx * 0.5f
            val y = ((base - t * speed) % 1f + 1f) % 1f
            val x = rx * w
            val r = (1.2f + rx * 2.2f).dp.toPx()
            val twinkle = 0.5f + 0.5f * sin((t * 8f + i) * PI.toFloat())
            val a = (if (dark) 0.22f else 0.16f) * (0.35f + 0.65f * twinkle)
            drawCircle(color = primary.copy(alpha = a), radius = r, center = Offset(x, y * h))
        }
    }
}

/** 全局极光背景：两团主题色光斑缓慢漂移（blur 让边缘化开，模拟景深）。 */
@Composable
fun AuroraBackground(enabled: Boolean) {
    val bg = MaterialTheme.colorScheme.background
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val dark = isDarkScheme()

    Box(Modifier.fillMaxSize().background(bg)) {
        if (!enabled) return@Box

        val t by rememberInfiniteTransition(label = "aurora").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 22_000, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "drift",
        )
        val a1 = if (dark) 0.42f else 0.30f
        val a2 = if (dark) 0.30f else 0.20f
        Box(
            Modifier
                .size(420.dp)
                .offset(x = (-140 + 70 * t).dp, y = (-100 + 60 * t).dp)
                .blur(90.dp)
                .background(primary.copy(alpha = a1), CircleShape),
        )
        Box(
            Modifier
                .size(380.dp)
                .offset(x = (150 - 60 * t).dp, y = (380 + 90 * t).dp)
                .blur(110.dp)
                .background(secondary.copy(alpha = a2), CircleShape),
        )
    }
}
