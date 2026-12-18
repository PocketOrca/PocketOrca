package com.pocketorca.bot.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * 顶栏手写矢量图标（vc55）：零新依赖、不涨包体，替代 emoji（☰/＋/⚙）。
 * 描边用白色烘焙，显示时经 Icon 的 tint 统一染成 onSurface。
 */
object TopIcons {
    private fun builder(name: String) = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )

    /** 历史：三条横线（☰） */
    val History: ImageVector = builder("History").apply {
        path(
            fill = null,
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
        ) {
            moveTo(4f, 7f); horizontalLineTo(20f)
            moveTo(4f, 12f); horizontalLineTo(20f)
            moveTo(4f, 17f); horizontalLineTo(13f)
        }
    }.build()

    /** 新对话：加号 */
    val NewChat: ImageVector = builder("NewChat").apply {
        path(
            fill = null,
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
        ) {
            moveTo(12f, 5f); verticalLineTo(19f)
            moveTo(5f, 12f); horizontalLineTo(19f)
        }
    }.build()

    /** 设置：调音台滑杆（三条线 + 三个旋钮），比齿轮少细节、小尺寸更清晰 */
    val Settings: ImageVector = builder("Settings").apply {
        path(
            fill = null,
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
        ) {
            // 三条轨道
            moveTo(4f, 6f); horizontalLineTo(20f)
            moveTo(4f, 12f); horizontalLineTo(20f)
            moveTo(4f, 18f); horizontalLineTo(20f)
            // 三个旋钮（短竖杠，圆帽描边即成「 knob 」）
            moveTo(15f, 3.8f); verticalLineTo(8.2f)
            moveTo(8f, 9.8f); verticalLineTo(14.2f)
            moveTo(17f, 15.8f); verticalLineTo(20.2f)
        }
    }.build()
}
