package com.pocketorca.bot.core.tools

import com.pocketorca.bot.core.memo.MemoryWindows
import com.pocketorca.bot.core.memo.RecentChat
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 近期对话注入块（跨会话记忆的确定性路径）：格式、排除本会话、条数/长度上限。 */
class RecentChatTest {

    private val tz = TimeZone.of("Asia/Shanghai")

    private fun turn(id: Long, cid: String, role: String, content: String, ts: Long) =
        MemoryWindows.Turn(id, cid, role, content, ts)

    /* ---------------- vc21 相关性门控 ---------------- */

    private fun sampleTurns(): List<MemoryWindows.Turn> {
        val ts = 1797130861000L
        return listOf(
            turn(1, "conv_a", "user", "我下周三去杭州出差", ts),
            turn(2, "conv_a", "assistant", "已记：下周三去杭州出差。", ts + 1000),
            turn(3, "conv_a", "user", "我的车是黑色途观", ts + 2000),
        )
    }

    @Test
    fun unrelatedShortQuestionDropsBlock() {
        // 真机 vc20 事故：问「我的车？」却答成杭州出差 —— 无实词的短问句不该注入全量原文
        assertNull(RecentChat.build(sampleTurns(), "conv_self", tz, query = "我的车？"))
    }

    @Test
    fun recallQuestionKeepsAllLines() {
        val block = assertNotNull(RecentChat.build(sampleTurns(), "conv_self", tz, query = "我之前说过什么"))
        assertTrue(block.contains("杭州"), block)
        assertTrue(block.contains("黑色途观"), block)
    }

    @Test
    fun contentTermsFilterToRelevantLines() {
        val block = assertNotNull(RecentChat.build(sampleTurns(), "conv_self", tz, query = "途观那件事"))
        assertTrue(block.contains("黑色途观"), block)
        assertTrue(!block.contains("杭州"), block)
    }

    @Test
    fun noTermHitDropsBlock() {
        assertNull(RecentChat.build(sampleTurns(), "conv_self", tz, query = "股票情况"))
    }

    @Test
    fun recallQuestionDetector() {
        assertTrue(RecentChat.isRecallQuestion("我上次说去哪了"))
        assertTrue(RecentChat.isRecallQuestion("还记得我说过的吗"))
        assertTrue(!RecentChat.isRecallQuestion("现在几点"))
        assertTrue(!RecentChat.isRecallQuestion("我的车是什么"))
        // vc60：裸「历史」是普通内容词，不是回忆问句（「讲讲唐朝的历史」曾被判回忆 → 注入旧文拒答）
        assertTrue(!RecentChat.isRecallQuestion("讲讲唐朝的历史"))
        assertTrue(!RecentChat.isRecallQuestion("中国历史上有哪些朝代"))
        // 与「对话/记录」同现才算问历史记录
        assertTrue(RecentChat.isRecallQuestion("看看我们的聊天历史"))
        assertTrue(RecentChat.isRecallQuestion("之前的对话历史里说过什么"))
    }

    /** vc60：多词查询只命中一个泛词时不再注入（唐朝历史曾被旧消息里的「历史」拖进量子力学原文）。 */
    @Test
    fun genericSingleTermHitDoesNotPullOldSession() {
        val ts = 1797130861000L
        val turns = listOf(
            turn(1, "conv_a", "user", "讲讲量子力学的历史", ts),
            turn(2, "conv_a", "assistant", "量子力学是20世纪初诞生的革命性物理学科，其发展历史充满了天才的洞察。", ts + 1000),
        )
        assertNull(RecentChat.build(turns, "conv_self", tz, query = "讲讲唐朝的历史"))
        // 单词查询仍要能命中（实词只有 1 个时不做 ≥2 要求）
        assertNotNull(RecentChat.build(turns, "conv_self", tz, query = "量子力学"))
    }

    @Test
    fun buildsBlockFromOtherSessionsOnly() {
        val ts = 1797130861000L // 2026-12-13 11:01 CST
        val turns = listOf(
            turn(1, "conv_a", "user", "我下周三去杭州出差", ts),
            turn(2, "conv_a", "assistant", "你下周三要去杭州出差。", ts + 1000),
            turn(3, "conv_self", "user", "本会话的问题不该出现在注入块", ts + 2000),
        )
        val block = assertNotNull(RecentChat.build(turns, "conv_self", tz))
        assertTrue(block.startsWith("【系统注入·历史对话】"), block)
        assertTrue(block.contains("- [12-13 11:01] 用户：我下周三去杭州出差"), block)
        assertTrue(block.contains("助手：你下周三要去杭州出差。"), block)
        assertTrue(!block.contains("本会话的问题"), block)
        assertTrue(block.contains("不要联想编造"), block)
        assertTrue(block.contains("recall_chat"), block)
    }

    @Test
    fun emptyWhenOnlySelfSession() {
        val turns = listOf(turn(1, "conv_self", "user", "只有本会话", 1L))
        assertNull(RecentChat.build(turns, "conv_self", tz))
    }

    @Test
    fun capsCountAndTruncatesLongContent() {
        val turns = (1..20).map { i ->
            turn(i.toLong(), "conv_a", if (i % 2 == 0) "assistant" else "user", "消息$i" + "长".repeat(200), i * 1000L)
        }
        val block = assertNotNull(RecentChat.build(turns, "conv_self", tz))
        val lines = block.lines().filter { it.startsWith("- [") }
        assertEquals(RecentChat.MAX_MSGS, lines.size)
        assertTrue(lines.first().contains("消息13"), lines.first()) // 取最后 8 条：13..20
        assertTrue(lines.last().contains("消息20"), lines.last())
        assertTrue(lines.last().contains("…"), lines.last())
        val body = lines.last().substringAfter("：")
        assertTrue(body.length <= RecentChat.MAX_CHARS + 1, "截断后长度=${body.length}")
    }

    @Test
    fun skipsBlankAndUnknownRoles() {
        val turns = listOf(
            turn(1, "conv_a", "user", "  ", 1000L),
            turn(2, "conv_a", "tool", "工具输出不该进注入块", 2000L),
            turn(3, "conv_a", "assistant", "唯一有效行", 3000L),
        )
        val block = assertNotNull(RecentChat.build(turns, "conv_self", tz))
        assertTrue(block.contains("唯一有效行"), block)
        assertTrue(!block.contains("工具输出"), block)
    }
}
