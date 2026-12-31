package com.pocketorca.bot

import com.pocketorca.bot.ui.stripMarkdownEmphasis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** P2-2（v0.1.1 任务书 §P2-2）：CitationText 剥 markdown 强调符——vc73c 真机实锤 `**` 星号裸露。 */
class EmphasisTest {

    @Test
    fun `bold markers are stripped and span recorded`() {
        val (plain, spans) = stripMarkdownEmphasis("**米勒兰**出任法国总统")
        assertEquals("米勒兰出任法国总统", plain)
        assertEquals(1, spans.size)
        assertTrue(spans[0].bold && !spans[0].italic)
        assertEquals(0, spans[0].start)
        assertEquals(3, spans[0].end)
    }

    @Test
    fun `italic single star works`() {
        val (plain, spans) = stripMarkdownEmphasis("这是*重点*内容")
        assertEquals("这是重点内容", plain)
        assertEquals(1, spans.size)
        assertTrue(spans[0].italic && !spans[0].bold)
        assertEquals(2, spans[0].start)
        assertEquals(4, spans[0].end)
    }

    @Test
    fun `lone marker stays literal`() {
        val (plain, spans) = stripMarkdownEmphasis("5 * 3 = 15")
        assertEquals("5 * 3 = 15", plain)
        assertTrue(spans.isEmpty())
    }

    @Test
    fun `text without emphasis is untouched`() {
        val (plain, spans) = stripMarkdownEmphasis("1923年法国总统是谁 [1] https://a.b/c")
        assertEquals("1923年法国总统是谁 [1] https://a.b/c", plain)
        assertTrue(spans.isEmpty())
    }

    @Test
    fun `mixed bold and italic offsets stay correct`() {
        val (plain, spans) = stripMarkdownEmphasis("a **甲** b *乙* c")
        assertEquals("a 甲 b 乙 c", plain)
        assertEquals(2, spans.size)
        assertEquals(2, spans[0].start); assertEquals(3, spans[0].end)
        assertTrue(spans[0].bold)
        assertEquals(6, spans[1].start); assertEquals(7, spans[1].end)
        assertTrue(spans[1].italic)
    }
}
