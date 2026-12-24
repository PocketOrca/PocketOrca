package com.pocketorca.bot.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import com.pocketorca.bot.BuildConfig
import com.pocketorca.bot.R

/** PocketOrca 字标：Cormorant Garamond SemiBold（优雅高对比衬线体）。 */
actual val BrandFont: FontFamily = FontFamily(
    // 静态实例化后的 TTF（OS/2 usWeightClass=600）；Font(resId) 非 Composable，可在 val 初始化
    Font(R.font.cormorant_garamond_semibold, weight = FontWeight.SemiBold),
)

/** 主版本号：与 build.gradle.kts 的 versionName 同源，编译期注入。 */
actual val AppVersionName: String = BuildConfig.VERSION_NAME

/** 虎鲸图标（透明底 PNG，取自全新应用图标资源包 Standalone 层）。 */
@Composable
actual fun OrcaMark(size: Dp, modifier: Modifier) {
    Image(
        painter = painterResource(R.drawable.orca_logo),
        contentDescription = "PocketOrca",
        contentScale = ContentScale.Fit,
        modifier = modifier.size(size),
    )
}

/** PocketOrca-LLM 图标（vc77：从真机安装包 base.apk 提取的 ic_launcher）。 */
@Composable
actual fun OrcaLlmMark(size: Dp, modifier: Modifier) {
    Image(
        painter = painterResource(R.drawable.pocketorca_llm_icon),
        contentDescription = "PocketOrca-LLM",
        contentScale = ContentScale.Fit,
        modifier = modifier.size(size),
    )
}
