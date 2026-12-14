package com.pocketorca.bot

import com.pocketorca.bot.core.ChatEvent
import com.pocketorca.bot.core.ChatMessage
import com.pocketorca.bot.core.ChatService
import com.pocketorca.bot.core.ChatStore
import com.pocketorca.bot.core.Role
import com.pocketorca.bot.core.Settings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P0-4（1214 FIXPLAN §4）：停止生成也落原文层——「界面可见 = 库里有」。
 * 停止留下的是残句，UI 也是残句，一致即正确；onMessage 回调在 stopped 收尾时也必须收到。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StoppedReplyPersistTest {

    /** 第一块立刻到，之后长延迟（虚拟时间）——模拟「读到一半点停止」。 */
    private class StallService(private val first: String) : ChatService {
        override suspend fun listModels(baseUrl: String, apiKey: String): List<String> = listOf("m1")
        override fun stream(history: List<ChatMessage>, settings: Settings, sessionId: String?): Flow<ChatEvent> = flow {
            emit(ChatEvent.Delta(first))
            delay(60_000)
            emit(ChatEvent.Delta("（后半句，永远不该出现）"))
        }
    }

    private val settings = Settings(baseUrl = "http://x/v1", model = "m", useMock = false)

    @Test
    fun stoppedReplyStillPersistsViaOnMessage() = runTest {
        val recorded = mutableListOf<Triple<String, String, String>>()
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = ChatStore(
            scope,
            { StallService("你说得对，我") },
            onMessage = { cid, role, text -> recorded.add(Triple(cid, role, text)) },
        )
        store.load(emptyList())
        store.onInput("你好")
        store.send(settings)
        testScheduler.advanceTimeBy(2_000) // 吐字泵把首块铺出来，流仍在半途
        assertTrue(store.state.value.streaming, "此刻应仍在流式")
        assertTrue(store.state.value.messages[1].text.isNotEmpty())

        store.stop() // 用户停止：finish(stopped=true)
        scope.advanceUntilIdle()

        val bot = store.state.value.messages[1]
        assertTrue(bot.done && !bot.streaming)
        assertTrue(bot.text.isNotEmpty(), "UI 可见残句")

        // P0-4：停止后残句也必须落原文层
        val assistantRows = recorded.filter { it.second == "assistant" }
        assertEquals(1, assistantRows.size, "停止后 onMessage(assistant) 必须仍回调一次，实际 $recorded")
        assertEquals(bot.text, assistantRows[0].third, "落库内容必须与 UI 一致")
        assertTrue(assistantRows[0].first.isNotEmpty(), "cid 必须带上")

        // 旁证：user 侧也已落库
        assertEquals("你好", recorded.first { it.second == "user" }.third)
    }
}
