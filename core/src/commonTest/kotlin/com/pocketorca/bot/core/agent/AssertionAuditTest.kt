package com.pocketorca.bot.core.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** P0-1 动作断言：宣称已写入但没有对应成功调用 → 判谎报（并给出补执行参数）。 */
class AssertionAuditTest {

    @Test
    fun lieWhenClaimHasNoToolCall() {
        val lie = AssertionAudit.audit("已记到便签：明天买牛奶", emptySet(), "记到便签：明天买牛奶")
        assertNotNull(lie)
        assertEquals("已记到便签", lie.claim)
        assertEquals("note", lie.catchUpTool)
        assertEquals("明天买牛奶", lie.catchUpText)
    }

    @Test
    fun noLieWhenToolSucceeded() {
        assertNull(AssertionAudit.audit("已记到便签：明天买牛奶", setOf("note"), "记到便签：明天买牛奶"))
        assertNull(AssertionAudit.audit("已记住", setOf("remember"), "记住我对花生过敏"))
        // note 也算兑现「已记下」
        assertNull(AssertionAudit.audit("已记下", setOf("note"), "记到便签：明天买牛奶"))
    }

    @Test
    fun historyStatementIsNotAudited() {
        assertNull(AssertionAudit.audit("之前已记到便签：明天买牛奶", emptySet(), "记到便签：明天买牛奶"))
        assertNull(AssertionAudit.audit("你上次已记住我的车是途观", emptySet(), "记住我的车是途观"))
    }

    @Test
    fun rememberCatchUpUsesWriteIntent() {
        val lie = AssertionAudit.audit("已经记住啦", emptySet(), "帮我记住：我的车是黑色途观")
        assertNotNull(lie)
        assertEquals("remember", lie.catchUpTool)
        assertEquals("我的车是黑色途观", lie.catchUpText)
    }

    @Test
    fun noCatchUpWithoutExtractableContent() {
        val lie = AssertionAudit.audit("已记到便签", emptySet(), "帮我整理一下这些东西")
        assertNotNull(lie)
        assertNull(lie.catchUpTool)
    }

    @Test
    fun emptyOrUnrelatedTextIsFine() {
        assertNull(AssertionAudit.audit("", emptySet(), "你好"))
        assertNull(AssertionAudit.audit("今天天气不错", emptySet(), "你好"))
    }
}
