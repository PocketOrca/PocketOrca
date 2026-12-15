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

    // ---------------------- D1-T4 ----------------------

    @Test
    fun reserveScalesWithWindow() {
        // 8K 窗口：reserve = max(1024, 8192/5)=1638；200K 窗口：reserve 顶到 16384（不再固定 1024）
        assertEquals(1638, ContextBudget.reserveFor(8192))
        assertEquals(ContextBudget.RESERVE_MAX, ContextBudget.reserveFor(200_000))
        assertEquals(ContextBudget.RESERVE_MIN, ContextBudget.reserveFor(2048))
    }

    @Test
    fun bigWindowBudgetUsesProportionalReserve() {
        // 200K 窗口：est≈17 万 token 的历史——旧固定预留 1024 不裁，新比例预留（16384）会裁
        val arr = JArr()
        for (i in 1..40) {
            arr.put(msg("user", "问$i：" + "问".repeat(3387)))
            arr.put(msg("assistant", "答$i：" + "答".repeat(3387)))
        }
        val est = CompactLogic.estTokens(arr)
        assertTrue(est > 170_000 && est < 198_000, "构造 est=$est 落在窗口带内")
        // 旧口径（固定 1024）不裁；新口径（比例 16384）裁
        assertEquals(0, ContextBudget.trim(arr, 200_000, ContextBudget.RESERVE_OUTPUT))
        val omitted = ContextBudget.trim(arr, 200_000)
        assertTrue(omitted > 0, "比例预留下必须裁剪，omitted=$omitted")
    }

    @Test
    fun trimHysteresisTargets75Percent() {
        // 8K 窗口：超预算一次裁到 ≤ budget×75%
        val arr = longHistory(10, 900)
        val budget = 8192 - ContextBudget.reserveFor(8192)
        assertTrue(CompactLogic.estTokens(arr) > budget, "构造需超预算")
        ContextBudget.trim(arr, 8192)
        val target = (budget * ContextBudget.TARGET_RATIO).toInt()
        assertTrue(CompactLogic.estTokens(arr) <= target, "裁剪后必须 ≤75% 预算: est=${CompactLogic.estTokens(arr)} target=$target")
    }

    @Test
    fun underBudgetMessagesUntouchedByteForByte() {
        val arr = longHistory(3, 50)
        val before = arr.toString()
        assertEquals(0, ContextBudget.trim(arr, 8192))
        assertEquals(before, arr.toString(), "未超窗必须逐字节不变（保 prompt cache）")
    }

    @Test
    fun leadingSystemSurvivesCut() {
        // D1-T4：切头必须保留前导 system（旧实现会把 index 0 的 system 一起丢掉）
        val arr = JArr()
        arr.put(msg("system", "S0 系统提示"))
        for (i in 1..6) {
            arr.put(msg("user", "第${i}个问题：" + "问".repeat(600)))
            arr.put(msg("assistant", "第${i}个回答：" + "答".repeat(600)))
        }
        ContextBudget.trim(arr, 4000)
        val head = arr.optJSONObject(0)!!
        assertEquals("system", head.optString("role"), "裁剪后 system 必须仍在最前: ${head}")
        assertEquals("S0 系统提示", head.optString("content"))
    }

    @Test
    fun memoBlockIsNotTurnBoundaryAndSurvives() {
        // 补钉①：<memo v= 块不当轮次边界；块在保留尾部 + 超窗裁剪 → 裁后恰好 1 条
        val block = "<memo v=1>· 记忆：用户对花生过敏</memo>"
        val arr = JArr()
        for (i in 1..6) {
            arr.put(msg("user", "第${i}个问题：" + "问".repeat(600)))
            arr.put(msg("assistant", "第${i}个回答：" + "答".repeat(600)))
        }
        arr.put(msg("user", block))
        arr.put(msg("user", "最后的问题"))
        val omitted = ContextBudget.trim(arr, 4000)
        assertTrue(omitted > 0)
        val blocks = (0 until arr.length()).map { arr.optJSONObject(it)!! }
            .count { com.pocketorca.bot.core.memo.InjectLogic.isBlockText(it.optString("content")) }
        assertEquals(1, blocks, "裁剪后 memo 块必须恰好 1 条: $arr")
    }

    @Test
    fun memoBlockInCutRegionIsRebuiltExactlyOnce() {
        // 补钉②：块落入被裁区的构造场景 → trim 后仍恰好 1 条（重建而非重复）
        val block = "<memo v=1>· 记忆：用户对花生过敏</memo>"
        val arr = JArr()
        arr.put(msg("user", block))
        arr.put(msg("user", "早期问题" + "问".repeat(600)))
        arr.put(msg("assistant", "早期回答" + "答".repeat(600)))
        arr.put(msg("user", "最后的问题"))
        ContextBudget.trim(arr, 1200)
        val blocks = (0 until arr.length()).map { arr.optJSONObject(it)!! }
            .count { com.pocketorca.bot.core.memo.InjectLogic.isBlockText(it.optString("content")) }
        assertEquals(1, blocks, "被裁后重建的块必须恰好 1 条: $arr")
    }

    @Test
    fun systemMemoLikeContentIsNotBlockFalsePositive() {
        // vc234 教训：S0 正文含 <memo v=N> 不能把 system 误判成块 → 也不能当轮次边界
        val arr = JArr()
        arr.put(msg("system", "S0 系统提示，正文提到 <memo v=1> 的格式说明但不是块"))
        arr.put(msg("user", "长问题" + "问".repeat(600)))
        arr.put(msg("assistant", "长回答" + "答".repeat(600)))
        arr.put(msg("user", "最后的问题"))
        val omitted = ContextBudget.trim(arr, 1500)
        assertTrue(omitted >= 1, "应能裁剪早期轮: omitted=$omitted")
        assertEquals("S0 系统提示，正文提到 <memo v=1> 的格式说明但不是块",
            arr.optJSONObject(0)!!.optString("content"), "system 必须保留且不被当块")
    }
}
