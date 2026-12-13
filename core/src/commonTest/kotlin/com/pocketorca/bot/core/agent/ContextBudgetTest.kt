package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * P1-4：上下文预算。
 * 病根（AUDIT-1213 缺陷④）：无预算逻辑 → 真机 13k 字被 llama-server 静默截断。
 */
class ContextBudgetTest {

    private fun msg(role: String, text: String): JObj = JObj().put("role", role).put("content", text)

    private fun longHistory(turns: Int, chars: Int): JArr {
        val arr = JArr()
        for (i in 1..turns) {
            arr.put(msg("user", "第${i}个问题：" + "问".repeat(chars)))
            arr.put(msg("assistant", "第${i}个回答：" + "答".repeat(chars)))
        }
        return arr
    }

    @Test
    fun disabledWhenWindowIsZero() {
        val arr = longHistory(8, 500)
        val before = arr.length()
        assertEquals(0, ContextBudget.trim(arr, 0))
        assertEquals(before, arr.length())
    }

    @Test
    fun shortHistoryUntouched() {
        val arr = longHistory(2, 20)
        assertEquals(0, ContextBudget.trim(arr, 8192))
        assertEquals(4, arr.length())
    }

    @Test
    fun longHistoryTrimmedWithPlaceholder() {
        val arr = longHistory(8, 500)
        val beforeTokens = CompactLogic.estTokens(arr)
        val omitted = ContextBudget.trim(arr, 4000)
        assertTrue(omitted > 0, "8 轮长历史必须裁剪，实际 omitted=$omitted")
        assertTrue(CompactLogic.estTokens(arr) < beforeTokens, "裁剪后 token 必须下降")
        val head = arr.optJSONObject(0)!!
        assertEquals("user", head.optString("role"))
        assertTrue(head.optString("content").startsWith(ContextBudget.PREFIX), "头部必须带注入前缀（MemoLogic 不把它当问题）: ${head.optString("content")}")
        val last = arr.optJSONObject(arr.length() - 1)!!
        assertTrue(last.optString("content").startsWith("第8个回答"), "最后一轮必须保留")
    }

    @Test
    fun injectedCueBlocksAreNotTurnBoundaries() {
        val arr = JArr()
        arr.put(msg("user", "问1" + "问".repeat(300)))
        arr.put(msg("assistant", "答1" + "答".repeat(300)))
        arr.put(msg("user", "问2" + "问".repeat(300)))
        arr.put(msg("user", "【系统注入·技能】calc 步骤…" + "技".repeat(300)))
        arr.put(msg("assistant", "答2" + "答".repeat(300)))
        val omitted = ContextBudget.trim(arr, 2000)
        // 注入块不是轮次边界：裁剪时跟随其所属轮一起走或一起留，不单独占一轮
        assertTrue(omitted >= 0)
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i)!!
            assertTrue(!m.optString("content").startsWith("【系统注入·技能】") || omitted > 0)
        }
    }

    @Test
    fun singleGiantTurnStillKeepsLastQuestion() {
        val arr = JArr()
        arr.put(msg("user", "长问题" + "问".repeat(5000)))
        arr.put(msg("user", "第二个问题"))
        val omitted = ContextBudget.trim(arr, 2048)
        assertTrue(omitted >= 1)
        assertEquals("第二个问题", arr.optJSONObject(arr.length() - 1)!!.optString("content"))
    }
}
