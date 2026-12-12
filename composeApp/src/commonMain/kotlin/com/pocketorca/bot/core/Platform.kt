package com.pocketorca.bot.core

/** 时钟注入点（expect/actual）：commonMain 不触平台 API。 */
expect fun nowMillis(): Long

/** 历史列表时间（对应 web 端 toLocaleString zh-CN：M月d日 HH:mm）。 */
expect fun formatDateTime(millis: Long): String
