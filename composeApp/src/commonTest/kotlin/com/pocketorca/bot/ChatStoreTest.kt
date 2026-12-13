package com.pocketorca.bot

import com.pocketorca.bot.core.ChatEvent
import com.pocketorca.bot.core.ChatMessage
import com.pocketorca.bot.core.ChatService
import com.pocketorca.bot.core.ChatStore
import com.pocketorca.bot.core.MockChatService
import com.pocketorca.bot.core.Role
import com.pocketorca.bot.core.Settings
import com.pocketorca.bot.core.formatStats
import com.pocketorca.bot.core.titleOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ChatStoreTest {

    private class ChunkService(private val chunks: List<String>) : ChatService {
        override suspend fun listModels(baseUrl: String, apiKey: String): List<String> = listOf("m1")
        override fun stream(history: List<ChatMessage>, settings: Settings, sessionId: String?): Flow<ChatEvent> = flow {
            chunks.forEach { emit(ChatEvent.Delta(it)) }
        }
    }

    private val settings = Settings(baseUrl = "http://x/v1", model = "m", useMock = false)

    @Test
    fun sendAppendsUserAndStreamsAssistant() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = ChatStore(scope, { ChunkService(listOf("你", "好", "！")) })
        store.load(emptyList())

        store.onInput("在吗")
        store.send(settings)
        assertTrue(store.state.value.streaming)
        assertEquals(2, store.state.value.messages.size)
        assertEquals(Role.USER, store.state.value.messages[0].role)

        scope.advanceUntilIdle()
        val bot = store.state.value.messages[1]
        assertEquals("你好！", bot.text)
        assertFalse(bot.streaming)
        assertTrue(bot.done)
        assertFalse(store.state.value.streaming)
        assertTrue(store.state.value.stats.contains("chunk"))
    }

    @Test
    fun blankInputIgnored() = runTest {
        val store = ChatStore(this, { ChunkService(emptyList()) })
        store.load(emptyList())
        store.onInput("   ")
        store.send(settings)
        assertTrue(store.state.value.messages.isEmpty())
    }

    @Test
    fun unconfiguredBlocksSendWithExplicitError() = runTest {
        val store = ChatStore(this, { ChunkService(emptyList()) })
        store.load(emptyList())
        store.onInput("hi")
        store.send(Settings())
        assertTrue(store.state.value.messages.isEmpty())
        assertTrue(store.state.value.error.contains("未配置模型"))
    }

    @Test
    fun longChunkIsPacedWithoutLosingText() = runTest {
        // 本地模型一次吐一大块：吐字泵切片后必须一字不差拼回（含 emoji 代理对不拆断）
        val body = "第一句。" + "这是很长的一段中文内容，用来验证吐字泵不会丢字。".repeat(20) + "😀结束"
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = ChatStore(scope, { ChunkService(listOf(body)) })
        store.load(emptyList())
        store.onInput("hi")
        store.send(settings)
        scope.advanceUntilIdle()
        assertEquals(body, store.state.value.messages[1].text)
        assertTrue(store.state.value.messages[1].done)
    }

    @Test
    fun stopFinalizesStreamingMessage() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = ChatStore(scope, { ChunkService(listOf("A", "B", "C")) })
        store.load(emptyList())
        store.onInput("hi")
        store.send(settings)
        scope.advanceUntilIdle()
        store.stop()
        assertFalse(store.state.value.streaming)
        assertTrue(store.state.value.messages.none { it.streaming })
    }

    @Test
    fun firstMessageSetsTruncatedTitleAndNewChatSwitches() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = ChatStore(scope, { ChunkService(listOf("ok")) })
        store.load(emptyList())
        val firstId = store.state.value.currentId

        store.onInput("一二三四五六七八九十一二三四五六七八九十超出部分")
        store.send(settings)
        scope.advanceUntilIdle()
        assertEquals("一二三四五六七八九十一二三四五六七八九十...", store.state.value.current?.title)

        store.newChat()
        val newId = store.state.value.currentId
        assertTrue(newId != null && newId != firstId)
        assertEquals(2, store.state.value.conversations.size)
        assertTrue(store.state.value.messages.isEmpty())
    }

    @Test
    fun mockServiceHasSameSignature() = runTest {
        val ids = MockChatService().listModels("", "")
        assertEquals(listOf("mock-qwen3.6-35b", "mock-glm-4.7-flash"), ids)

        val chunks = mutableListOf<String>()
        MockChatService(firstTokenDelayMs = 0, chunkDelayMs = 0)
            .stream(listOf(ChatMessage(1, Role.USER, "hello")), Settings(useMock = true))
            .collect { ev -> if (ev is ChatEvent.Delta) chunks += ev.text }
        val reply = chunks.joinToString("")
        assertTrue(reply.contains("（mock）收到：hello"))
    }

    @Test
    fun titleAndStatsFormatting() {
        assertEquals("短标题", titleOf("短标题"))
        assertEquals("12345678901234567890...", titleOf("12345678901234567890123"))
        assertEquals("3 chunk · 首字 0.40s · 1.2s", formatStats(3, 400, 1200, false))
        assertEquals("2 chunk · 0.5s · 已停止", formatStats(2, null, 500, true))
        assertEquals("", formatStats(0, null, 10, false))
    }

    @Test
    fun accentPaletteIdsUniqueAndFallback() {
        val ids = com.pocketorca.bot.ui.AccentPalette.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue("orange" in ids && "violet" in ids)
        assertEquals("orange", com.pocketorca.bot.ui.AccentPalette.byId("not-exist").id)
        assertEquals("blue", com.pocketorca.bot.ui.AccentPalette.byId("blue").id)
    }
}
