package com.pocketorca.bot.ui

import androidx.compose.runtime.Composable

/**
 * vc76/77 欢迎引导：PocketOrca-LLM 生态入口的平台能力位（expect/actual）。
 * 三态：已安装（显示「已安装 + 打开」）/ 未安装（引导去 pocketorca.com）/
 * 平台不支持（iOS 无 LLM app，整块隐藏防误导；v0.2 内置引擎 / MetalFX 后按需换语义）。
 */
enum class LlmAppStatus { INSTALLED, NOT_INSTALLED, NOT_SUPPORTED }

/** 当前平台的 PocketOrca-LLM 安装状态。 */
@Composable
expect fun rememberLlmAppStatus(): LlmAppStatus

/** 尝试打开 PocketOrca-LLM app；返回是否成功（拉起失败=false，调用方显式提示）。 */
@Composable
expect fun rememberLaunchOrcaLlmApp(): () -> Boolean
