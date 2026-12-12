package com.pocketorca.bot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import com.pocketorca.bot.core.ApiUrl
import com.pocketorca.bot.core.Sse

class CoreLogicTest {

    @Test
    fun sseDataOfOnlyAcceptsDataLines() {
        assertEquals("{\"a\":1}", Sse.dataOf("data: {\"a\":1}"))
        assertEquals("[DONE]", Sse.dataOf("data:[DONE]"))
        assertNull(Sse.dataOf("event: message"))
        assertNull(Sse.dataOf(": keep-alive"))
        assertNull(Sse.dataOf("data: "))
    }

    @Test
    fun sseContentExtractsDelta() {
        val payload = """{"choices":[{"delta":{"content":"你好"},"index":0}]}"""
        assertEquals("你好", Sse.contentOf(payload))
        assertEquals("", Sse.contentOf("""{"choices":[{"delta":{"content":""}}]}"""))
        assertNull(Sse.contentOf("""{"choices":[{"delta":{}}]}"""))
        assertNull(Sse.contentOf("""{"choices":[]}"""))
        assertNull(Sse.contentOf("[DONE]"))
        assertNull(Sse.contentOf("not json"))
    }

    @Test
    fun apiUrlNormalizes() {
        assertEquals("https://api.x.com/v1/chat/completions", ApiUrl.chatCompletions("https://api.x.com"))
        assertEquals("https://api.x.com/v1/chat/completions", ApiUrl.chatCompletions("https://api.x.com/"))
        assertEquals("https://api.x.com/v1/chat/completions", ApiUrl.chatCompletions("https://api.x.com/v1"))
        assertEquals("http://192.168.1.246:8080/v1/chat/completions", ApiUrl.chatCompletions("http://192.168.1.246:8080"))
        assertEquals("", ApiUrl.chatCompletions("   "))
    }

    @Test
    fun modelsUrlNormalizes() {
        assertEquals("https://api.x.com/v1/models", ApiUrl.models("https://api.x.com"))
        assertEquals("https://api.x.com/v1/models", ApiUrl.models("https://api.x.com/v1/"))
        assertEquals("http://192.168.1.213:8080/v1/models", ApiUrl.models("http://192.168.1.213:8080"))
        assertEquals("", ApiUrl.models(""))
    }

    @Test
    fun modelIdsParsedFromListResponse() {
        val body = """{"object":"list","data":[{"id":"qwen3.6-35b"},{"id":"glm-4.7-flash"}]}"""
        assertEquals(listOf("qwen3.6-35b", "glm-4.7-flash"), Sse.modelIds(body))
        assertEquals(emptyList(), Sse.modelIds("""{"data":[]}"""))
        assertEquals(emptyList(), Sse.modelIds("not json"))
        assertEquals(emptyList(), Sse.modelIds("""{"error":{"message":"bad key"}}"""))
    }
}
