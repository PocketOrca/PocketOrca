package com.pocketorca.bot.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

actual fun nowMillis(): Long = System.currentTimeMillis()

actual fun formatDateTime(millis: Long): String =
    if (AppLang.english) {
        SimpleDateFormat("MMM d, HH:mm", Locale.ENGLISH).format(Date(millis))
    } else {
        SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(Date(millis))
    }

actual fun systemPrefersEnglish(): Boolean =
    try {
        Locale.getDefault().language.startsWith("en")
    } catch (_: Throwable) {
        false
    }
