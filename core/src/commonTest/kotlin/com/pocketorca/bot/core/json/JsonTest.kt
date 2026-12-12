package com.pocketorca.bot.core.json

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** org.json 兼容序列化：转义与字段顺序必须逐字节一致（golden 的 messagesMd5 依赖它）。 */
class JsonTest {

    @Test
    fun objWritesInsertionOrderAndOrgJsonEscapes() {
        val o = JObj().put("role", "user").put("content", "<memo v=1>\n…\t\"a\"\\b</memo>/x")
        assertEquals(
            "{\"role\":\"user\",\"content\":\"<memo v=1>\\n\\u2026\\t\\\"a\\\"\\\\b<\\/memo>\\/x\"}",
            o.toString(),
        )
    }

    @Test
    fun controlAndC1CharsAreUnicodeEscapedLikeOrgJson() {
        assertEquals("{\"c\":\"\\u0001\\u001f\\u0085\\u200b\"}", JObj().put("c", "\u0001\u001F\u0085\u200B").toString())
        // 0x20 空格与 0x2100 边界外不转义
        assertEquals("{\"c\":\" \u2100\"}", JObj().put("c", " \u2100").toString())
    }

    @Test
    fun numbersFollowOrgJsonNumberToString() {
        assertEquals("[1,0.5,0.65,2]", JArr().put(1).put(0.5).put(0.65).put(2.0).toString())
        assertEquals("{\"n\":null}", JObj().put("n", null).toString())
    }

    @Test
    fun optStringFallsBackLikeOrgJson() {
        val o = JObj().put("a", "x").put("b", 3)
        assertEquals("x", o.optString("a"))
        assertEquals("", o.optString("missing"))
        assertEquals("def", o.optString("missing", "def"))
        assertEquals("3", o.optString("b"))
        assertEquals(1, o.optInt("missing", 1))
    }

    @Test
    fun arrayPutAtIndexPadsWithNullLikeOrgJson() {
        val a = JArr().put("x")
        a.put(3, "y")
        assertEquals("[\"x\",null,null,\"y\"]", a.toString())
        a.put(1, "z")
        assertEquals("[\"x\",\"z\",null,\"y\"]", a.toString())
    }

    @Test
    fun parseRoundTripsWithEscapes() {
        val text = "[{\"role\":\"user\",\"content\":\"<memo v=1>\\n[今天] 2026-12-12\\n<\\/memo>\"}]"
        val parsed = parseJson(text) as JArr
        assertEquals(text, parsed.toString())
        val m = parsed.optJSONObject(0)!!
        assertTrue(m.optString("content").startsWith("<memo v=1>\n[今天]"))
    }
}
