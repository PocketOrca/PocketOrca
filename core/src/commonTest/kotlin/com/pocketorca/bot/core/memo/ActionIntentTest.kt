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

    // NF-1224：裸「便签」引导式（便签后紧跟标点）
    @Test
    fun noteBareLeadWithComma() {
        assertEquals("明天买牛奶", ActionIntent.note("便签，明天买牛奶")?.text)
        assertEquals("明天买牛奶", ActionIntent.note("便签,明天买牛奶")?.text)
    }

    @Test
    fun noteBareLeadWithColon() {
        assertEquals("周五交物业费", ActionIntent.note("便签：周五交物业费")?.text)
        assertEquals("周五交物业费", ActionIntent.note("便签:周五交物业费")?.text)
    }

    @Test
    fun noteBareLeadRejectsReadAndNouns() {
        // 读取/名词不误写
        assertNull(ActionIntent.note("便签里有什么"))
        assertNull(ActionIntent.note("便签本"))
        assertNull(ActionIntent.note("便签清单有哪些"))
        // 空格式不做
        assertNull(ActionIntent.note("便签 明天买牛奶"))
        // 引导后为空不写
        assertNull(ActionIntent.note("便签，"))
    }

    @Test
    fun noteBareLeadRejectsQuestions() {
        assertNull(ActionIntent.note("便签，明天几号"))
        assertNull(ActionIntent.note("便签：今天多少钱"))
    }

    @Test
    fun noteBareLeadKeepsExistingPrefixes() {
        // 既有前缀行为逐字节不变
        assertEquals("明天买牛奶", ActionIntent.note("便签记一下明天买牛奶")?.text)
        assertEquals("明天买牛奶", ActionIntent.note("便签帮我记明天买牛奶")?.text)
        assertEquals("交水电费", ActionIntent.note("记到便签：交水电费")?.text)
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

    // ------------------------------------------------ vc60 便签读向 / 倒装 / 日期上下文

    @Test
    fun noteReadDetected() {
        assertTrue(ActionIntent.isNoteRead("便签里都记了什么？"))
        assertTrue(ActionIntent.isNoteRead("看看便签里有什么"))
        assertTrue(ActionIntent.isNoteRead("帮我列一下便签清单"))
        assertFalse(ActionIntent.isNoteRead("记到便签：买牛奶"))
        assertFalse(ActionIntent.isNoteRead("把牛奶记到便签"))
        assertFalse(ActionIntent.isNoteRead("今天天气怎么样"))
    }

    // ------------------------------------------------ vc61 产物列表

    @Test
    fun artifactListDetected() {
        assertTrue(ActionIntent.isArtifactList("我保存过哪些文章"))
        assertTrue(ActionIntent.isArtifactList("我有哪些产物"))
        assertTrue(ActionIntent.isArtifactList("帮我列一下保存的文章"))
        // 写文章 / 读某篇 / 泛问都不误命中
        assertFalse(ActionIntent.isArtifactList("帮我写一篇关于冬天的短文"))
        assertFalse(ActionIntent.isArtifactList("把PocketOrca-LLM 介绍那篇读一下"))
        assertFalse(ActionIntent.isArtifactList("这篇文章写得怎么样"))
    }

    @Test
    fun invertedNoteIsRecognized() {
        assertEquals("明天要交电费", ActionIntent.note("帮我把明天要交电费记到便签")?.text)
        assertEquals("周五买牛奶", ActionIntent.note("将周五买牛奶写到便签")?.text)
        assertNull(ActionIntent.note("把明天要交电费记到便签，几号截止？"))
    }

    private val TZ = kotlinx.datetime.TimeZone.of("Asia/Shanghai")
    // 2026-12-19 10:58 CST（周六）
    private val NOW = 1797649080000L

    @Test
    fun dateContextComputesRelativeDays() {
        val ctx = ActionIntent.dateContext("下周三去杭州，还有几天？", NOW, TZ)!!
        assertTrue(ctx.contains("2026-12-19"), ctx)
        assertTrue(ctx.contains("周六"), ctx)
        assertTrue(ctx.contains("「下周三」= 2026-12-23 周三"), ctx)
        assertTrue(ctx.contains("还有 4 天"), ctx)
        // 「还有几天」不带日期短语也给今天+禁令，不给编造空间
        val ctx2 = ActionIntent.dateContext("我什么时候去杭州出差？", NOW, TZ)!!
        assertTrue(ctx2.contains("2026-12-19"), ctx2)
        assertFalse(ctx2.contains("还有 4 天"), ctx2)
        // 非日期问句不触发
        assertNull(ActionIntent.dateContext("今天天气怎么样", NOW, TZ))
        assertNull(ActionIntent.dateContext("帮我算一下 23*45", NOW, TZ))
        // 明天：距今天 1 天
        val ctx3 = ActionIntent.dateContext("明天要交电费，还有几天？", NOW, TZ)!!
        assertTrue(ctx3.contains("「明天」= 2026-12-20 周日") && ctx3.contains("还有 1 天"), ctx3)
    }
}
