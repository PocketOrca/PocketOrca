package com.pocketorca.bot.core.memo

import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * vc147 窗口行为断言随迁（旧 testVc147 中与 MemoryWindows 相关的部分；vc147E 为源码断言，不迁）。
 */
class MemoryWindowsTest {

    private val TZ = TimeZone.of("Asia/Shanghai")

    @Test
    fun vc147Windows() {
        val t1 = mutableListOf(
            MemoryWindows.Turn(1L, "main", "user", "第一条", 1730000000000L),
            MemoryWindows.Turn(2L, "main", "assistant", "第二条", 1730000060000L),
        )
        val w1 = MemoryWindows.build(t1, 700, TZ)
        assertEquals(1, w1.size, "vc147A: 短消息合并成一个窗口")
        assertEquals("chat/main#1", w1[0].rel, "vc147A: 块身份锚首条消息 id")
        assertTrue(w1[0].text.contains("[20"), "vc147A: 块头带日期")
        assertTrue(w1[0].text.contains(" user] "), "vc147A: 块头带角色")
        assertTrue(w1[0].text.contains("第一条"), "vc147A: 正文保留")
        assertEquals(1730000060000L, w1[0].ts, "vc147A: 窗口 ts=最后一条时间")

        t1.add(MemoryWindows.Turn(3L, "main", "user", "第三条", 1730000120000L))
        val w2 = MemoryWindows.build(t1, 700, TZ)
        assertEquals(w1[0].rel, w2[0].rel, "vc147B: 追加后块身份不变（增量语义）")
        assertTrue(w2[0].text.contains("第三条"), "vc147B: 正文已含新消息")
        assertTrue(w2[0].ts > w1[0].ts, "vc147B: ts 随最后一条前移")

        val big = StringBuilder()
        repeat(400) { big.append("内容块") }
        val t2 = listOf(
            MemoryWindows.Turn(10L, "main", "user", big.toString(), 1730000000000L),
            MemoryWindows.Turn(11L, "main", "assistant", big.toString(), 1730000100000L),
        )
        val w3 = MemoryWindows.build(t2, 700, TZ)
        assertTrue(w3.size > 1, "vc147C: 超长内容切成多窗口")
        assertTrue(w3.all { it.text.length <= 1400 }, "vc147C: 每窗口都在容量内")

        val t3 = listOf(MemoryWindows.Turn(20L, "main", "user", "   ", 1730000000000L))
        assertEquals(0, MemoryWindows.build(t3, 700, TZ).size, "vc147D: 空白消息不生成窗口")
    }
}
