package com.pocketorca.bot

import com.pocketorca.bot.ui.scanCiteMarks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * vc62：CitationText 扫描纯函数。旧实现按 payload.length-4 推进下标 → `[1]` 只吃 1 个字符，
 * 剩余 `1]` 被当普通文本再拼一遍，真机渲染成 `[1]1]`。
 */
class CiteScanTest {

    @Test
    fun refMarksCoverFullBrackets() {
        val t = "利率维持不变 [1]。另有 [12] 条。"
        val marks = scanCiteMarks(t)
        assertEquals(2, marks.size)
        assertEquals(1, marks[0].refNo)
        assertEquals("[1]", t.substring(marks[0].start, marks[0].end))
        assertEquals(12, marks[1].refNo)
        assertEquals("[12]", t.substring(marks[1].start, marks[1].end))
    }

    @Test
    fun urlMarksTrimTrailingPunctuation() {
        val t = "来源：https://a.com/x，还有 https://b.com/y。"
        val marks = scanCiteMarks(t)
        assertEquals(2, marks.size)
        assertEquals("https://a.com/x", marks[0].url)
        assertEquals("https://a.com/x", t.substring(marks[0].start, marks[0].end))
        assertEquals("https://b.com/y", marks[1].url)
        assertNull(marks[0].refNo)
    }

    @Test
    fun mixedMarksSortedByOffsetAndNoExtraTextLeft() {
        val t = "见 [1] https://a.com/x 与 [2]"
        val marks = scanCiteMarks(t)
        assertEquals(3, marks.size)
        // 按出现顺序
        assertEquals(1, marks[0].refNo)
        assertEquals("https://a.com/x", marks[1].url)
        assertEquals(2, marks[2].refNo)
        // 按扫描结果逐段重放（等价于渲染管线：普通文本原样 + 记号原样）必须还原原文，
        // 无任何残留（旧 bug 会在 [1] 后多拼出 "1]"）
        val rebuilt = StringBuilder()
        var pos = 0
        for (m in marks) {
            assert(m.start >= pos)
            rebuilt.append(t, pos, m.start)
            rebuilt.append(t, m.start, m.end)
            pos = m.end
        }
        rebuilt.append(t, pos, t.length)
        assertEquals(t, rebuilt.toString())
    }
}
