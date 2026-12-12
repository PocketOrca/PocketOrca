package com.pocketorca.bot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.pocketorca.bot.core.MockChatService
import com.pocketorca.bot.net.KtorChatService
import com.pocketorca.bot.ui.AppRoot

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashGuard.install(this)
        val persistence = AndroidPersistence(this)
        setContent {
            AppRoot(
                persistence = persistence,
                serviceFor = { settings ->
                    if (settings.useMock) MockChatService() else KtorChatService()
                },
            )
        }
    }
}
