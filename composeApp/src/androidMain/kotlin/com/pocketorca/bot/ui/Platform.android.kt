package com.pocketorca.bot.ui

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * PocketOrca-LLM 的 applicationId（S25 真机 pm list packages 实据：com.dawoer.npullm）。
 * 坑：llama-apk 树 build.gradle 写的 com.example.llama.aichat 不是真机包名，勿照抄。
 */
private const val LLM_PACKAGE = "com.dawoer.npullm"

@Composable
actual fun rememberLlmAppStatus(): LlmAppStatus {
    val ctx = LocalContext.current
    return remember {
        if (ctx.packageManager.getLaunchIntentForPackage(LLM_PACKAGE) != null) {
            LlmAppStatus.INSTALLED
        } else {
            LlmAppStatus.NOT_INSTALLED
        }
    }
}

@Composable
actual fun rememberLaunchOrcaLlmApp(): () -> Boolean {
    val ctx = LocalContext.current
    return remember(ctx) {
        {
            runCatching {
                val intent = ctx.packageManager.getLaunchIntentForPackage(LLM_PACKAGE)
                if (intent == null) false
                else {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(intent)
                    true
                }
            }.getOrDefault(false)
        }
    }
}
