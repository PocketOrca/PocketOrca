package com.pocketorca.bot.ui

import androidx.compose.runtime.Composable

/**
 * vc76 欢迎引导：PocketOrca-LLM 生态入口的平台能力位（expect/actual）。
 * Android = 检测已安装则可一键打开；iOS/v0.2 内置引擎上线后按需换语义
 * （iOS 无 LLM app，届时隐藏 logo 区块直接走手填 API / 内置模型）。
 */

/** 当前平台能否打开 PocketOrca-LLM app。 */
@Composable
expect fun rememberCanLaunchLlmApp(): Boolean

/** 尝试打开 PocketOrca-LLM app；返回是否成功（未安装/拉起失败=false，调用方显式提示）。 */
@Composable
expect fun rememberLaunchOrcaLlmApp(): () -> Boolean
