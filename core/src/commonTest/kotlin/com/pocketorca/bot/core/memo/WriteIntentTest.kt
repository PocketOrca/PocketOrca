package com.pocketorca.bot.core.memo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 写入意图识别（vc21）：只认祈使句开头的「记住…」，对陈述句与提问一律不写。
 *
 * 反面实据：vc20 真机模型对「帮我记住：我的车是黑色途观」回「已记」却零写入 → 写入必须确定性。
 */
class WriteIntentTest {

    @Test
    fun stripsPolitePrefixAndColon() {
        assertEquals("我的车是黑色途观", WriteIntent.content("帮我记住：我的车是黑色途观"))
        assertEquals("我对花生过敏", WriteIntent.content("记住我对花生过敏"))
        assertEquals("周五取快递", WriteIntent.content("帮我记一下，周五取快递。"))
        assertEquals("带伞", WriteIntent.content("别忘了带伞"))
    }

    @Test
    fun ignoresStatementWithoutImperative() {
        // 陈述句不擅自入库（那是模型判断的活儿）
        assertNull(WriteIntent.content("我下周三去杭州出差"))
        assertNull(WriteIntent.content("我的车是黑色途观"))
        // 动词不在句首 = 不是祈使
        assertNull(WriteIntent.content("你能记住我的生日吗"))
    }

    @Test
    fun ignoresEmptyOrParticleOnly() {
        assertNull(WriteIntent.content("记住"))
        assertNull(WriteIntent.content("记住了吗"))
        assertNull(WriteIntent.content("别忘了"))
        assertNull(WriteIntent.content(""))
        assertNull(WriteIntent.content(null))
    }

    @Test
    fun keepsContentWithInternalPunctuation() {
        assertEquals("下周三去杭州出差，记得订酒店", WriteIntent.content("记一下下周三去杭州出差，记得订酒店"))
    }

    @Test
    fun rejectsOverlongPayload() {
        assertNull(WriteIntent.content("记住" + "啊".repeat(200)))
    }

    // ------------------------------------------------ P1-5 切句 / 提问 / 提醒

    @Test
    fun splitsFactFromFollowUpQuestion() {
        val w = WriteIntent.parse("帮我记住：我对花生过敏，顺便告诉我今天几号")!!
        assertEquals("我对花生过敏", w.content)
        assertEquals("顺便告诉我今天几号", w.rest)
        // 有剩余问题时 content() 便捷入口返回 null（由调用方走 parse）
        assertNull(WriteIntent.content("帮我记住：我对花生过敏，顺便告诉我今天几号"))
    }

    @Test
    fun questionIsNeverWrittenAsFact() {
        assertNull(WriteIntent.parse("记住，我的车是什么颜色？"))
        assertNull(WriteIntent.parse("帮我记住我生日是哪天"))
    }

    @Test
    fun reminderIsUnsupported() {
        val w = WriteIntent.parse("提醒我明天开会")!!
        assertTrue(w.unsupported)
        val w2 = WriteIntent.parse("到点叫我起床") // 不以提醒动词开头 → 不命中
        assertNull(w2)
    }

    /** vc60：问句带「吗？」曾被 trimEnd('吗') 剥成陈述句写进记忆（真机「记住，明天会下雨吗？」→ 已记住：明天会下雨）。 */
    @Test
    fun questionWithTrailingMaIsNotWritten() {
        assertNull(WriteIntent.parse("记住，明天会下雨吗？"))
        assertNull(WriteIntent.parse("帮我记住，明天要带伞吗"))
        // 正常陈述（没有疑问词）仍要能写
        assertEquals("明天会下雨", WriteIntent.content("记住，明天会下雨"))
        assertEquals("明天带伞", WriteIntent.content("记住，明天带伞"))
    }

    /** vc60：「别忘了提醒我周三买牛奶」命中「别忘了」≠「提醒我」，曾被当事实写入。 */
    @Test
    fun reminderAfterOtherVerbIsUnsupported() {
        val w = WriteIntent.parse("别忘了提醒我周三买牛奶")!!
        assertTrue(w.unsupported)
        assertTrue(WriteIntent.parse("记住，提醒我明天开会")!!.unsupported)
        // 「提醒我的闹钟」是陈述不是提醒请求
        val ok = WriteIntent.parse("记住，我的闹钟铃声是提醒我的鸟叫")
        assertTrue(ok != null && !ok.unsupported)
    }
}
