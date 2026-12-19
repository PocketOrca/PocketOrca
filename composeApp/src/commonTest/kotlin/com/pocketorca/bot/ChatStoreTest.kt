package com.pocketorca.bot

import com.pocketorca.bot.core.ChatEvent
import com.pocketorca.bot.core.ChatMessage
import com.pocketorca.bot.core.ChatService
import com.pocketorca.bot.core.ChatStore
import com.pocketorca.bot.core.MockChatService
import com.pocketorca.bot.core.Role
import com.pocketorca.bot.core.Settings
import com.pocketorca.bot.core.expandQuotesForModel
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

    private class RecordingService(private val chunksPerCall: List<List<String>>) : ChatService {
        val histories = mutableListOf<List<ChatMessage>>()
        private var call = 0
        override suspend fun listModels(baseUrl: String, apiKey: String): List<String> = listOf("m1")
        override fun stream(history: List<ChatMessage>, settings: Settings, sessionId: String?): Flow<ChatEvent> = flow {
            histories += history
            val chunks = chunksPerCall.getOrElse(call) { chunksPerCall.last() }
            call++
            chunks.forEach { emit(ChatEvent.Delta(it)) }
        }
    }

    @Test
    fun quoteGoesToNextUserMessageAndIsExpandedForModel() = runTest {
        val svc = RecordingService(listOf(listOf("好的")))
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = ChatStore(scope, { svc })
        store.load(emptyList())

        val quoted = "第一段。\n" + "被引用的整段原文，很长。".repeat(30)
        store.setQuote(quoted)
        store.onInput("再解释一下第二点")
        store.send(settings)
        assertTrue(store.state.value.streaming)
        val userMsg = store.state.value.messages[0]
        assertEquals("再解释一下第二点", userMsg.text)
        assertEquals(quoted, userMsg.quote)
        assertEquals("", store.state.value.quote) // 发送后引用条清空

        scope.advanceUntilIdle()
        val h = svc.histories.single()
        // 模型侧：引用扩成紧贴其前的独立 user 块（整段全文），用户原话保持末条 user 原文
        assertEquals(2, h.size)
        assertEquals(Role.USER, h[0].role)
        assertTrue(h[0].text.contains(quoted))
        assertEquals(Role.USER, h[1].role)
        assertEquals("再解释一下第二点", h[1].text)
    }

    @Test
    fun quoteWithoutInputIsNotSentAndCanBeCleared() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = ChatStore(scope, { RecordingService(listOf(listOf("x"))) })
        store.load(emptyList())
        store.setQuote("被引用")
        store.onInput("   ")
        store.send(settings)
        assertTrue(store.state.value.messages.isEmpty())
        assertEquals("被引用", store.state.value.quote)

        store.clearQuote()
        assertEquals("", store.state.value.quote)
    }

    @Test
    fun resendUserTruncatesAfterThatUserAndReruns() = runTest {
        val svc = RecordingService(listOf(listOf("回答1"), listOf("回答2"), listOf("重答")))
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = ChatStore(scope, { svc })
        store.load(emptyList())
        store.onInput("第一问")
        store.send(settings)
        scope.advanceUntilIdle()
        store.onInput("第二问")
        store.setQuote("回答1")
        store.send(settings)
        scope.advanceUntilIdle()
        assertEquals(4, store.state.value.messages.size)

        // 对第 2 条（index=2，第二问）重新发送：截断到第二问（含）并重跑
        store.resendUser(2, settings)
        assertTrue(store.state.value.streaming)
        assertEquals(4, store.state.value.messages.size)
        assertEquals("第二问", store.state.value.messages[2].text)
        assertEquals("回答1", store.state.value.messages[2].quote)
        scope.advanceUntilIdle()
        assertEquals(4, store.state.value.messages.size)
        assertEquals("重答", store.state.value.messages[3].text)
        // 送模型的历史：第二问带引用 → 展开为 [u1, a1, 引用块, 第二问]，最后一条仍是用户原话
        val h = svc.histories.last()
        assertEquals(4, h.size)
        assertEquals(listOf(Role.USER, Role.ASSISTANT, Role.USER, Role.USER), h.map { it.role })
        assertTrue(h[2].text.contains("回答1"))
        assertEquals("第二问", h.last().text)
    }

    @Test
    fun resendUserIgnoresAssistantIndex() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val store = ChatStore(scope, { RecordingService(listOf(listOf("回答1"))) })
        store.load(emptyList())
        store.onInput("问题")
        store.send(settings)
        scope.advanceUntilIdle()
        store.resendUser(1, settings) // 助手消息不是 user → 不动作
        assertFalse(store.state.value.streaming)
        assertEquals(2, store.state.value.messages.size)
    }

    @Test
    fun expandQuotesForModelKeepsUserTextAsLastUser() {
        val msgs = listOf(
            ChatMessage(1, Role.USER, "原问题", done = true),
            ChatMessage(2, Role.ASSISTANT, "原回答", done = true),
            ChatMessage(3, Role.USER, "追问", quote = "原回答", done = true),
        )
        val out = expandQuotesForModel(msgs)
        assertEquals(4, out.size)
        assertEquals("原回答", out[2].text.removePrefix("【引用消息】\n"))
        assertEquals("追问", out.last().text)
        assertEquals(Role.USER, out.last().role)
    }
}
