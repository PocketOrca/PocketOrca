package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.json.parseJson
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * P0-3：tool_calls 分片拼装（非标准服务端兼容）。
 * 四条用例来自 AUDIT-1213 装置 ⑮⑯⑰ 与缺陷③。
 */
class SseParseTest {

    private fun frags(json: String): JArr = parseJson(json) as JArr

    private fun assemble(json: String): List<JObj> {
        val acc = mutableListOf<JObj>()
        SseParse.assembleToolCalls(frags(json), acc)
        return acc
    }

    private fun JObj.name(): String = this.optJSONObject("function")?.optString("name", "") ?: ""
    private fun JObj.args(): String = this.optJSONObject("function")?.optString("arguments", "") ?: ""

    @Test
    fun duplicateNameFragmentsDoNotCorruptName() {
        val acc = assemble(
            """
            [
              {"index":0,"id":"n1","type":"function","function":{"name":"calc","arguments":"{\"expr\":"}},
              {"index":0,"id":"n1","type":"function","function":{"name":"calc","arguments":"\"3*3\"}"}}
            ]
            """.trimIndent(),
        )
        assertEquals(1, acc.size)
        assertEquals("calc", acc[0].name())
        assertEquals("{\"expr\":\"3*3\"}", acc[0].args())
    }

    @Test
    fun missingIndexTwoCallsSplitById() {
        val acc = assemble(
            """
            [
              {"id":"x1","type":"function","function":{"name":"calc","arguments":"{\"expr\":\"4*4\"}"}},
              {"id":"x2","type":"function","function":{"name":"now","arguments":"{}"}}
            ]
            """.trimIndent(),
        )
        assertEquals(2, acc.size)
        assertEquals("calc", acc[0].name())
        assertEquals("now", acc[1].name())
    }

    @Test
    fun newIdOnSameIndexStartsNewCall() {
        val acc = assemble(
            """
            [
              {"index":0,"id":"a","type":"function","function":{"name":"calc","arguments":"{\"expr\":\"1"}},
              {"index":0,"id":"b","type":"function","function":{"name":"now","arguments":"{}"}}
            ]
            """.trimIndent(),
        )
        assertEquals(2, acc.size)
        assertEquals("a", acc[0].optString("id"))
        assertEquals("b", acc[1].optString("id"))
        assertEquals("now", acc[1].name())
    }

    @Test
    fun doubleSentFullArgumentsNotAppendedTwice() {
        val acc = assemble(
            """
            [
              {"index":0,"id":"d","type":"function","function":{"name":"calc","arguments":"{\"expr\":\"5*5\"}"}},
              {"index":0,"id":"d","type":"function","function":{"name":"calc","arguments":"{\"expr\":\"5*5\"}"}}
            ]
            """.trimIndent(),
        )
        assertEquals(1, acc.size)
        assertEquals("{\"expr\":\"5*5\"}", acc[0].args())
    }

    @Test
    fun objectTypedArgumentsAreStringified() {
        val acc = assemble(
            """[{"index":0,"id":"o1","type":"function","function":{"name":"calc","arguments":{"expr":"5*5"}}}]""",
        )
        assertEquals("{\"expr\":\"5*5\"}", acc[0].args())
    }
}
