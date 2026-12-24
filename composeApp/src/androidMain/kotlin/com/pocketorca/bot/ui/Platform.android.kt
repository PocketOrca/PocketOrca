package com.pocketorca.bot.ui

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** PocketOrca-LLM 的 applicationId（llama-apk 树 build.gradle.kts 实据）。 */
private const val LLM_PACKAGE = "com.example.llama.aichat"

@Composable
actual fun rememberCanLaunchLlmApp(): Boolean {
    val ctx = LocalContext.current
    return remember { ctx.packageManager.getLaunchIntentForPackage(LLM_PACKAGE) != null }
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
