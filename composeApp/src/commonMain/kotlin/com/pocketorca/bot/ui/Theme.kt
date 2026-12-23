package com.pocketorca.bot.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.pocketorca.bot.core.LANG_EN
import com.pocketorca.bot.core.LANG_SYSTEM
import com.pocketorca.bot.core.LANG_ZH

/** 主题色板：多套配色，设置页可切（持久化在 Settings.accent）。 */
data class Accent(val id: String, val label: String, val seed: Color)

object AccentPalette {
    val all: List<Accent> = listOf(
        Accent("orange", L("橙","Orange"), Color(0xFFEA580C)),
        Accent("amber", L("琥珀","Amber"), Color(0xFFF59E0B)),
        Accent("gold", L("金","Gold"), Color(0xFFC9A227)),
        Accent("yellow", L("黄","Yellow"), Color(0xFFEAB308)),
        Accent("lime", L("青柠","Lime"), Color(0xFF84CC16)),
        Accent("emerald", L("绿","Green"), Color(0xFF059669)),
        Accent("teal", L("青绿","Teal"), Color(0xFF0D9488)),
        Accent("cyan", L("青","Cyan"), Color(0xFF0891B2)),
        Accent("sky", L("天蓝","Sky"), Color(0xFF0EA5E9)),
        Accent("blue", L("蓝","Blue"), Color(0xFF2563EB)),
        Accent("indigo", L("靛","Indigo"), Color(0xFF4F46E5)),
        Accent("violet", L("紫","Violet"), Color(0xFF7C3AED)),
        Accent("purple", L("罗兰","Lavender"), Color(0xFF9333EA)),
        Accent("fuchsia", L("品红","Magenta"), Color(0xFFC026D3)),
        Accent("pink", L("粉","Pink"), Color(0xFFDB2777)),
        Accent("rose", L("玫","Rose"), Color(0xFFE11D48)),
        Accent("red", L("红","Red"), Color(0xFFDC2626)),
        Accent("coral", L("珊瑚","Coral"), Color(0xFFF4511E)),
        Accent("wine", L("酒红","Wine"), Color(0xFF9F1239)),
        Accent("graphite", L("石墨","Graphite"), Color(0xFF475569)),
    )

    fun byId(id: String): Accent = all.firstOrNull { it.id == id } ?: all[0]
}

/** 深/浅色方案由 seed 推导；背景带少量主题色倾向（「染色玻璃」感）。 */
private fun darkScheme(seed: Color) = darkColorScheme(
    primary = seed,
    onPrimary = Color.White,
    secondary = lerp(seed, Color.White, 0.30f),
    background = lerp(Color(0xFF08090B), seed, 0.07f),
    onBackground = Color(0xFFE7E7EA),
    surface = lerp(Color(0xFF141518), seed, 0.06f),
    onSurface = Color(0xFFE7E7EA),
    surfaceVariant = lerp(Color(0xFF232529), seed, 0.08f),
    onSurfaceVariant = Color(0xFFA0A2A8),
    outline = Color(0xFF3A3D42),
    error = Color(0xFFF87171),
)

private fun lightScheme(seed: Color) = lightColorScheme(
    primary = seed,
    onPrimary = Color.White,
    secondary = lerp(seed, Color.Black, 0.18f),
    background = lerp(Color(0xFFF7F7F9), seed, 0.05f),
    onBackground = Color(0xFF17181A),
    surface = lerp(Color.White, seed, 0.02f),
    onSurface = Color(0xFF17181A),
    surfaceVariant = lerp(Color(0xFFF0F0F3), seed, 0.06f),
    onSurfaceVariant = Color(0xFF6B6D72),
    outline = Color(0xFFD5D7DB),
    error = Color(0xFFDC2626),
)

@Composable
fun PocketOrcaTheme(dark: Boolean, accentId: String, content: @Composable () -> Unit) {
    val seed = AccentPalette.byId(accentId).seed
    MaterialTheme(
        colorScheme = if (dark) darkScheme(seed) else lightScheme(seed),
        typography = Typography(),
        content = content,
    )
}

/** 正文字色预设（设置页可切，持久化在 Settings.fontColor）。 */
data class FontColorOption(val id: String, val label: String)

val FontColorOptions: List<FontColorOption> = listOf(
    FontColorOption("default", L("默认","Default")),
    FontColorOption("accent", L("主题","Theme")),
    FontColorOption("soft", L("柔和","Soft")),
    FontColorOption("contrast", L("高对比","Contrast")),
)

/** 把 fontColor id 解析成实际颜色；未知 id 回退默认（onBackground）。 */
@Composable
fun messageTextColor(id: String): Color = when (id) {
    "accent" -> MaterialTheme.colorScheme.primary
    "soft" -> MaterialTheme.colorScheme.onSurfaceVariant
    "contrast" -> if (isDarkScheme()) Color.White else Color(0xFF0A0A0C)
    else -> MaterialTheme.colorScheme.onBackground
}

/** 字号预设（sp）。 */
val FontSizeOptions: List<Pair<Int, String>> = listOf(13 to L("小","S"), 15 to L("标准","M"), 17 to L("大","L"), 20 to L("特大","XL"))

/** 背景风格预设。 */
data class BgStyleOption(val id: String, val label: String)

val BgStyleOptions: List<BgStyleOption> = listOf(
    BgStyleOption("solid", L("纯色","Solid")),
    BgStyleOption("effect", L("纯色+特效","Solid+FX")),
    BgStyleOption("aurora", L("极光","Aurora")),
)

/** 语言预设（Settings.language；system=跟随系统）。 */
data class LanguageOption(val id: String, val label: String)

val LanguageOptions: List<LanguageOption> = listOf(
    LanguageOption(LANG_SYSTEM, L("跟随系统","System")),
    LanguageOption(LANG_ZH, "中文"),
    LanguageOption(LANG_EN, "English"),
)
