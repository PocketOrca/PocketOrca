package com.pocketorca.bot.ui

import androidx.compose.runtime.Composable

/**
 * 系统返回键拦截（vc55）：commonMain 声明，androidMain 接 androidx.activity.compose.BackHandler。
 * AppRoot 用它保证：抽屉/记忆页开着时返回键先收层，不直接退出 App。
 */
@Composable
expect fun SystemBackHandler(enabled: Boolean, onBack: () -> Unit)
