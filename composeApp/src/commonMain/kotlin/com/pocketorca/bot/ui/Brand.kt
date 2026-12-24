package com.pocketorca.bot.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp

/**
 * 品牌资产（expect/actual：commonMain 只见接口，actual 走 Android 资源）。
 * - BrandFont：PocketOrca 字标用的优雅衬线体（Cormorant Garamond SemiBold）。
 * - OrcaMark：全新虎鲸应用图标 PNG（Standalone 透明底），替代原 🐋 emoji。
 */
expect val BrandFont: FontFamily

/** 主版本号（versionName，androidMain 从 BuildConfig 取；commonMain 只见接口）。 */
expect val AppVersionName: String

@Composable
expect fun OrcaMark(size: Dp, modifier: Modifier = Modifier)

/** PocketOrca-LLM 应用图标（从真机安装包提取；第二页 LLM 入口用，非虎鲸主 logo）。 */
@Composable
expect fun OrcaLlmMark(size: Dp, modifier: Modifier = Modifier)
