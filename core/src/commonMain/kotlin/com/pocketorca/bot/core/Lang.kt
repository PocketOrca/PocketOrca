package com.pocketorca.bot.core

/**
 * i18n Beta（1223）：当前语言开关 + 双语取词，core 单一定义（composeApp 同包引用）。
 * AppRoot 装载 settings 后写入 [AppLang.english]；core 的触发词表/工具描述与
 * composeApp 的 UI 文案都吃这一个开关。默认 false（中文），未装载前所有文案
 * 与旧版逐字节一致。
 */
object AppLang {
    var english: Boolean = false
}

/** 双语取词：英文档取 en，否则原样返回 zh。 */
fun L(zh: String, en: String): String = if (AppLang.english) en else zh

/** 设置项 language 的取值：system 跟随系统 / zh 简中 / en 英文。 */
const val LANG_SYSTEM = "system"
const val LANG_ZH = "zh"
const val LANG_EN = "en"

/** 解析生效语言（English = true）。system 档回落到平台 locale。 */
fun resolveEnglish(language: String, systemEnglish: Boolean): Boolean = when (language) {
    LANG_ZH -> false
    LANG_EN -> true
    else -> systemEnglish
}
