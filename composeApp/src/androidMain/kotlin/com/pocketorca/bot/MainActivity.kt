package com.pocketorca.bot

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.pocketorca.bot.core.MockChatService
import com.pocketorca.bot.net.AgentChatService
import com.pocketorca.bot.ui.AppRoot

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashGuard.install(this)
        val persistence = AndroidPersistence(this)
        // BC-5：正式路径走 agent loop（5 工具 + 记忆注入）；Mock 仍可离线演示。
        val agent = AgentChatService(this)
        setContent {
            AppRoot(
                persistence = persistence,
                serviceFor = { settings ->
                    if (settings.useMock) MockChatService() else agent
                },
                onMessage = { cid, role, text -> agent.record(cid, role, text) },
                onBackfill = { convs -> agent.backfillConversations(convs) },
                onSessionChange = { cid -> agent.newSession(cid) },
                memoryAdmin = agent,
            )
        }
    }
}
