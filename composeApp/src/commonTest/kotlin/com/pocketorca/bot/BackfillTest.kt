package com.pocketorca.bot

import com.pocketorca.bot.core.Backfill
import com.pocketorca.bot.core.ChatMessage
import com.pocketorca.bot.core.Conversation
import com.pocketorca.bot.core.Role
import kotlin.test.Test
import kotlin.test.assertEquals

/** BC-6 旧会话回填：摊平规则确定性 + 幂等前置条件（同输入同输出）。 */
class BackfillTest {

    private fun msg(id: Long, role: Role, text: String) = ChatMessage(id, role, text, done = true)

    private fun conv(id: String, createdAt: Long, vararg m: ChatMessage) =
        Conversation(id = id, title = "t", messages = m.toList(), createdAt = createdAt, updatedAt = createdAt)

    @Test
    fun mapsRolesOrderAndTimestamps() {
        val c = conv(
            "conv_1", 1000L,
            msg(1, Role.USER, "问"),
            msg(2, Role.ASSISTANT, "答"),
            msg(3, Role.USER, "再问"),
        )
        val t = Backfill.turns(listOf(c))
        assertEquals(listOf("user", "assistant", "user"), t.map { it.role })
        assertEquals(listOf("问", "答", "再问"), t.map { it.text })
        assertEquals(listOf("conv_1", "conv_1", "conv_1"), t.map { it.cid })
        assertEquals(listOf(1000L, 1001L, 1002L), t.map { it.ts })
    }

    @Test
    fun fallsBackWhenCreatedAtMissing() {
        val c = conv("conv_x", 0L, msg(1, Role.USER, "hi"))
        val t = Backfill.turns(listOf(c), fallbackBase = 42L)
        assertEquals(42L, t.single().ts)
    }

    @Test
    fun filtersBlank() {
        val c = conv(
            "conv_2", 10L,
            msg(1, Role.USER, "  "),
            msg(2, Role.ASSISTANT, "ok"),
        )
        val t = Backfill.turns(listOf(c))
        assertEquals(1, t.size)
        assertEquals("assistant", t.single().role)
        assertEquals(10L, t.single().ts)
    }

    @Test
    fun deterministicAcrossRuns() {
        val c = conv("conv_3", 5L, msg(1, Role.USER, "a"), msg(2, Role.ASSISTANT, "b"))
        assertEquals(
            Backfill.turns(listOf(c)).map { "${it.cid}|${it.role}|${it.text}|${it.ts}" },
            Backfill.turns(listOf(c)).map { "${it.cid}|${it.role}|${it.text}|${it.ts}" },
        )
    }
}
