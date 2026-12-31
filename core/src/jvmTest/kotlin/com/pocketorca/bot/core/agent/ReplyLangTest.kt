package com.pocketorca.bot.core.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** vc82（v0.1.1 P1）语言镜像：判定口径 + wrapper 三条任务书断言。 */
class ReplyLangTest {

    // ---------- isEnglish ----------

    @Test
    fun englishSentenceIsDetected() {
        assertTrue(ReplyLang.isEnglish("What is the capital of France?"))
        assertTrue(ReplyLang.isEnglish("hello there"))
    }

    @Test
    fun chineseSentenceIsNotEnglish() {
        assertFalse(ReplyLang.isEnglish("法国的首都是哪里？"))
        assertFalse(ReplyLang.isEnglish("帮我查一下 iPhone 16 的价格"))
        assertFalse(ReplyLang.isEnglish("我下周三去杭州出差"))
    }

    @Test
    fun digitsOrSymbolsOnlyDefaultsToChinese() {
        // 纯数字/符号/空串不触发 wrapper（中文零改动口径）
        assertFalse(ReplyLang.isEnglish("2 + 2 = ?"))
        assertFalse(ReplyLang.isEnglish(""))
        assertFalse(ReplyLang.isEnglish("ok"))
    }

    // ---------- wrap ----------

    @Test
    fun wrapKeepsExact1224Shape() {
        assertEquals(
            "[reply in English only]\n\nWhat time is it?\n\n(Reply in English only.)",
            ReplyLang.wrap("What time is it?"),
        )
    }

    // ---------- applyToMessages ----------

    @Test
    fun englishInputWrapsOnlyLastUserMessage() {
        val hist = listOf(
            "user" to "hi, who wrote Hamlet?",
            "assistant" to "It is generally attributed to William Shakespeare.",
            "user" to "and when was he born?",
        )
        val out = ReplyLang.applyToMessages(hist)
        assertEquals(3, out.size)
        assertEquals(hist[0], out[0]) // 早期 user 不动
        assertEquals(hist[1], out[1]) // 助手消息不动
        assertTrue(out[2].second.startsWith(ReplyLang.HEAD))
        assertTrue(out[2].second.endsWith(ReplyLang.TAIL))
        assertTrue(out[2].second.contains("and when was he born?"))
    }

    @Test
    fun chineseInputIsByteIdentical() {
        val hist = listOf(
            "user" to "帮我记住：我的车是黑色途观",
            "assistant" to "已记住。",
            "user" to "我的车是什么？",
        )
        assertEquals(hist, ReplyLang.applyToMessages(hist))
    }

    @Test
    fun assistantOnlyHistoryUntouched() {
        val hist = listOf("assistant" to "Hello!")
        assertEquals(hist, ReplyLang.applyToMessages(hist))
    }

    @Test
    fun emptyHistoryUntouched() {
        assertEquals(emptyList(), ReplyLang.applyToMessages(emptyList()))
    }
}
