package com.pocketorca.bot.core.memo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P0-1 动作意图：便签写入与算式抽取的确定性识别。
 *
 * 反面实据（AUDIT-1213）：真机「记到便签：…」「88×77」零工具调用 + 谎报 + 心算错。
 */
class ActionIntentTest {

    // ------------------------------------------------------------ note

    @Test
    fun noteExtractsContentAfterColon() {
        assertEquals("明天买牛奶", ActionIntent.note("记到便签：明天买牛奶")?.text)
        assertEquals("周五取快递", ActionIntent.note("帮我记到便签 周五取快递")?.text)
        assertEquals("交水电费", ActionIntent.note("在便签里记一下交水电费")?.text)
    }

    @Test
    fun noteIgnoresReadRequests() {
        assertNull(ActionIntent.note("看看便签里有什么"))
        assertNull(ActionIntent.note("帮我列一下便签清单"))
    }

    @Test
    fun noteIgnoresQuestionSentences() {
        // 句子里带问号/疑问词：可能有别的问题要答，交回模型（防止吞掉提问）
        assertNull(ActionIntent.note("记到便签：买牛奶，今天几号？"))
        assertNull(ActionIntent.note("记到便签：这个多少钱"))
    }

    @Test
    fun noteIgnoresNonNoteText() {
        assertNull(ActionIntent.note("帮我记住：我的车是黑色途观")) // 事实层归 WriteIntent
        assertNull(ActionIntent.note("你好"))
        assertNull(ActionIntent.note(""))
        assertNull(ActionIntent.note(null))
    }

    // ------------------------------------------------------------ calc

    @Test
    fun calcPlainSymbolExpression() {
        val h = ActionIntent.calc("88*77")!!
        assertEquals("88*77", h.expr)
        assertEquals("6776", h.value)
        assertEquals("2", ActionIntent.calc("1+1=?")?.value)
    }

    @Test
    fun calcChineseOperators() {
        val h = ActionIntent.calc("118 乘以 3 等于多少")!!
        assertEquals("118*3", h.expr)
        assertEquals("354", h.value)
        assertEquals("10", ActionIntent.calc("算一下 20 除以 2")?.value)
    }

    @Test
    fun calcParenthesesAndDecimal() {
        val h = ActionIntent.calc("这单 (1280+360)*0.8 多少钱")!!
        assertEquals("(1280+360)*0.8", h.expr)
        assertEquals("1312", h.value)
    }

    @Test
    fun calcRejectsDatesAndNonMath() {
        // 2026-12-13 会被解析成 2026-12-13=2001，必须拒
        assertNull(ActionIntent.calc("2026-12-13 是哪天"))
        assertNull(ActionIntent.calc("电话 138-0013-0000"))
        assertNull(ActionIntent.calc("今天几号"))
        assertNull(ActionIntent.calc("我说的是 3 个，不是 5 个"))
        assertNull(ActionIntent.calc("帮我记住：我买了 3 斤苹果"))
    }

    @Test
    fun calcRejectsUnparseableExpression() {
        assertNull(ActionIntent.calc("算一下 3*"))
        assertNull(ActionIntent.calc(""))
    }

    // ------------------------------------------------------------ 时间问题

    @Test
    fun pureTimeQuestionsRecognized() {
        assertTrue(ActionIntent.isTimeQuestion("今天几号"))
        assertTrue(ActionIntent.isTimeQuestion("现在几点了？"))
        assertTrue(ActionIntent.isTimeQuestion("今天星期几"))
        // 带别的内容（长句）不算纯时间问题
        assertFalse(ActionIntent.isTimeQuestion("帮我记住：我对花生过敏，顺便告诉我今天几号"))
        assertFalse(ActionIntent.isTimeQuestion("今天几号发工资"))
    }

    @Test
    fun embeddedTimeAskDetected() {
        assertTrue(ActionIntent.hasTimeAsk("帮我记住：我对花生过敏，顺便告诉我今天几号"))
        assertFalse(ActionIntent.hasTimeAsk("你好"))
    }
}
