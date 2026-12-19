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

    /** vc60：引用了旧助手消息里的「已保存：…」不是本轮宣称，不许误判谎报（真机 #512 复现）。 */
    @Test
    fun quotedOldClaimIsNotAudited() {
        assertNull(
            AssertionAudit.audit(
                "根据历史对话记录（消息#512），你之前问的是“把刚才写的西湖文章保存下来”，而助手回复的是“已保存：杭州西湖（artifact:2 #8b9696b3）”。",
                emptySet(),
                "刚才你讲的这两条河哪条更长？",
            ),
        )
        assertNull(AssertionAudit.audit("助手说：已保存：杭州西湖", emptySet(), "它好吗"))
        // 本轮真宣称仍然要审
        assertNotNull(AssertionAudit.audit("已保存：杭州西湖（artifact:2 #8b9696b3）", emptySet(), "写一篇西湖短文"))
    }

    /** vc61：反引号引用旧产物标题（「另一篇保存的文章是 `已保存：西湖的晨昏`」）不是宣称。 */
    @Test
    fun backtickQuotedTitleIsNotAudited() {
        assertNull(
            AssertionAudit.audit(
                "2. 另一篇保存的文章是 `已保存：西湖的晨昏`。",
                emptySet(),
                "这两篇是同一个东西吗",
            ),
        )
        assertNotNull(AssertionAudit.audit("已保存：西湖的晨昏（artifact:4 #e58caf47）", emptySet(), "写一篇西湖短文"))
    }
}
