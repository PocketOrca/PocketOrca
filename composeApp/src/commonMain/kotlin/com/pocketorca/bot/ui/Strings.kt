package com.pocketorca.bot.ui

import com.pocketorca.bot.core.AppLang

/**
 * i18n Beta（1223）：UI 层文案双语取词。
 * 调用形态 `L("中文", "English")`，英文档取 en，否则原样返回 zh（中文档文案与旧版逐字节一致）。
 * core 层（模型面向文本/触发词）不走这里，见 core Lang.kt 与各触发词表。
 */
fun L(zh: String, en: String): String = if (AppLang.english) en else zh
