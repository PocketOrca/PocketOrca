package com.pocketorca.bot.core

/** 平台系统语言是否英文（expect/actual，Android actual 读 Locale）。语言开关本体见 core Lang.kt。 */
expect fun systemPrefersEnglish(): Boolean
