package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.agent.ContextBudget
import com.pocketorca.bot.core.db.createJvmDb
import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import com.pocketorca.bot.core.port.FileMemoFiles
import com.pocketorca.bot.core.port.MapFlagStore
import com.pocketorca.bot.core.skills.Skills
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * MEMORY-v2-1215 M5：注入预算统一（合计 ≤INJECT_BUDGET tok，按优先级裁）+ 便签过期过滤开关。
 */
class MemoryM5Test {

    private val NOW = 1_797_800_000_000L

    private fun msg(role: String, content: String): JObj = JObj().put("role", role).put("content", content)

    private fun memoBlock(): String = listOf(
        "<memo v=1>",
        "[今天] 2026-12-15 星期二",
        "[设定] 你是 PocketOrca 助手。",
        "[常驻]",
        "[确] 用户叫老张，住杭州西湖区",
        "[备忘]",
        "- 买牛奶（今天）",
        "- 取快递",
        "</memo>",
    ).joinToString("\n")

    private fun historyBlock(filler: String): String =
        RecentChat.HEAD + "以下是与当前问题相关的历史对话原文窗口：\n- 用户：杭州出差" + filler + "\n回答只能依据上面原文。"

    private fun skillBlock(filler: String): String =
        Skills.INJECT_PREFIX + "当前任务适用技能「write_article」\n# 技能\n## 步骤\n1. 写正文\n2. save_artifact\n" + filler

    /** 组装四条注入：memo(事实+便签) / 技能 / 历史窗口 / 产物回读(tool)。 */
    private fun injectable(skillFiller: String, histFiller: String, toolText: String): JArr {
        val arr = JArr()
        arr.put(msg("system", "S0"))
        arr.put(msg("user", memoBlock()))
        arr.put(msg("user", skillBlock(skillFiller)))
        arr.put(msg("user", historyBlock(histFiller)))
        arr.put(msg("user", "帮我写一篇杭州游记"))
        arr.put(msg("assistant", "好的"))
        arr.put(msg("tool", toolText))
        return arr
    }

    /** vc46：真实工具结果（web_search 等）豁免注入预算（2000）；回读类（read_artifact/read_chat）仍计入。 */
    @Test
    fun realToolResultsExemptFromInjectBudget() {
        val big = "搜索结果正文".repeat(800) // 远超注入预算（2000）
        val arr = JArr()
        arr.put(msg("system", "S0"))
        arr.put(msg("user", "PS5 上有什么好玩的足球游戏"))
        arr.put(JObj().put("role", "assistant").put("content", "").put(
            "tool_calls", JArr().put(
                JObj().put("id", "c1").put("function", JObj().put("name", "web_search").put("arguments", "{}")),
            ),
        ))
        arr.put(JObj().put("role", "tool").put("tool_call_id", "c1").put("content", big))
        arr.put(JObj().put("role", "assistant").put("content", "").put(
            "tool_calls", JArr().put(
                JObj().put("id", "c2").put("function", JObj().put("name", "read_chat").put("arguments", "{}")),
            ),
        ))
        arr.put(JObj().put("role", "tool").put("tool_call_id", "c2").put("content", big))
        arr.put(msg("user", Skills.INJECT_PREFIX + "技能正文" + "补充".repeat(200)))

        // 豁免 web_search(c1)：read_chat(c2)+技能 仍按预算裁
        val freed = ContextBudget.fitInjections(arr, exemptToolIds = setOf("c1"))
        assertTrue(freed > 0)
        assertEquals(big, arr.optJSONObject(3)?.optString("content", "")) // 搜索结果原封不动
        assertTrue(arr.optJSONObject(6)?.optString("content", "")!!.contains("已按注入预算"))

        // 无豁免（旧口径）：搜索结果会被裁（回归对照）
        val arr2 = JArr().put(JObj().put("role", "tool").put("tool_call_id", "c1").put("content", big))
        ContextBudget.fitInjections(arr2)
        assertTrue(arr2.optJSONObject(0)?.optString("content", "") != big)
    }

    /** vc48 回归：AgentApi.nonReadbackToolIds 必须放「非回读」工具 id（vc47 曾传反成 readback）。 */
    @Test
    fun agentApiExemptSetCoversRealToolsNotReadbacks() {
        val names = mapOf("c1" to "web_search", "c2" to "read_chat", "c3" to "read_artifact", "c4" to "now")
        val exempt = com.pocketorca.bot.core.agent.ContextBudget.nonReadbackToolIds(names)
        assertTrue("c1" in exempt && "c4" in exempt)
        assertTrue("c2" !in exempt && "c3" !in exempt)
    }

    /** vc48 回归：search(非豁免→被算) vs read_chat(豁免→不算) 的 injectTokens 语义组合验证。 */
    @Test
    fun injectBudgetCountsSearchButNotReadbackAfterWiring() {
        val big = "搜索结果正文".repeat(400)
        val arr = JArr()
        arr.put(JObj().put("role", "tool").put("tool_call_id", "c_search").put("content", big))
        arr.put(JObj().put("role", "tool").put("tool_call_id", "c_read").put("content", big))
        val exempt = setOf("c_search")
        val t = ContextBudget.injectTokens(arr, exempt)
        assertTrue(t > 0 && t <= estOf(big), "read_chat 应计入、web_search 应豁免: $t")
    }

    private fun estOf(s: String): Int =
        ContextBudget.injectTokens(JArr().put(JObj().put("role", "tool").put("tool_call_id", "x").put("content", s)))

    @Test
    fun injectionsFitWithinBudgetByCuttingSkillTailFirst() {
        val arr = injectable(
            skillFiller = "步骤补充说明".repeat(150),
            histFiller = "原文细节".repeat(200),
            toolText = "▶ [12-14 10:00] 用户：" + "回读原文".repeat(500),
        )
        val before = ContextBudget.injectTokens(arr)
        assertTrue(before > ContextBudget.INJECT_BUDGET, "构造应超预算：$before")
        val freed = ContextBudget.fitInjections(arr)
        assertTrue(freed > 0)
        val after = ContextBudget.injectTokens(arr)
        assertTrue(after <= ContextBudget.INJECT_BUDGET, "裁后合计应 ≤预算：$after")
        val skill = arr.optJSONObject(2)!!.optString("content")
        assertTrue(skill.contains("技能正文已按注入预算截断"), "先裁技能正文尾巴：${skill.takeLast(60)}")
        assertTrue(skill.startsWith(Skills.INJECT_PREFIX), "技能前缀保留")
        val memo = arr.optJSONObject(1)!!.optString("content")
        assertTrue(memo.contains("[确] 用户叫老张"), "事实不动：$memo")
    }

    @Test
    fun slightlyOverBudgetOnlyClipsSkillTail() {
        val arr = injectable(
            skillFiller = "步骤补充说明".repeat(60),
            histFiller = "原文细节".repeat(10),
            toolText = "▶ 读回一小段",
        )
        val total = ContextBudget.injectTokens(arr)
        val freed = ContextBudget.fitInjections(arr, budget = total - 5)
        assertTrue(freed >= 5 && freed <= 10, "只超 5 tok 只需释放 ≈5 tok（二分粒度）：$freed")
        assertTrue(arr.optJSONObject(2)!!.optString("content").contains("技能正文已按注入预算截断"))
        val memo = arr.optJSONObject(1)!!.optString("content")
        assertTrue(memo.contains("[确] 用户叫老张") && memo.contains("[备忘]") && memo.contains("买牛奶"),
            "轻超只动技能尾巴，事实+便签原样：$memo")
        val hist = arr.optJSONObject(3)!!.optString("content")
        assertTrue(!hist.contains("截断"), "历史窗口不动：$hist")
    }

    @Test
    fun heavyOverBudgetCutsInPriorityOrder() {
        val arr = injectable(
            skillFiller = "步骤补充说明".repeat(60),
            histFiller = "原文细节".repeat(60),
            toolText = "▶ 回读原文".repeat(120),
        )
        // 伪装成「极紧预算」：事实>便签>历史>回读>技能，低优先级的先倒
        ContextBudget.fitInjections(arr, budget = 60)
        val memo = arr.optJSONObject(1)!!.optString("content")
        assertTrue(memo.contains("[确] 用户叫老张"), "事实保留到最后：$memo")
        assertTrue(!memo.contains("买牛奶") && !memo.contains("[备忘]"), "便签先于事实被裁：$memo")
        val skill = arr.optJSONObject(2)!!.optString("content")
        assertTrue(skill.startsWith(Skills.INJECT_PREFIX) && skill.length < 400, "技能只剩骨架：${skill.length}")
        val hist = arr.optJSONObject(3)!!.optString("content")
        assertTrue(hist.contains("已按注入预算省略") || hist.contains("历史窗口已按注入预算截断"), "历史窗口被裁：$hist")
        val tool = arr.optJSONObject(6)!!.optString("content")
        assertTrue(tool.contains("已按注入预算省略") || tool.contains("回读内容已按注入预算截断"), "回读被裁：$tool")
    }

    @Test
    fun underBudgetLeavesInjectionsUntouched() {
        val arr = JArr()
        arr.put(msg("user", memoBlock()))
        arr.put(msg("user", "你好"))
        val before = arr.toString()
        assertEquals(0, ContextBudget.fitInjections(arr))
        assertEquals(before, arr.toString(), "未超预算一个字都不动")
    }

    @Test
    fun expiredNoteFilteredByDefaultAndSwitchRestoresIt() {
        val db = createJvmDb()
        val tmp = createTempDir()
        val flags = MapFlagStore()
        val store = MemoStore(FileMemoFiles(tmp), flags, db) { NOW }
        val fs = store.facts()
        fs.put("", "", "OLD备注已到期", "", "note", "tool", "", 0.8, 0L, NOW, until = NOW - 1000L)
        fs.put("", "", "FRESH备注还有效", "", "note", "tool", "", 0.8, 0L, NOW, until = NOW + 86_400_000L)
        val on = store.noteLines()
        assertTrue(on.none { it.contains("OLD备注已到期") }, "默认过滤过期便签：$on")
        assertTrue(on.any { it.contains("FRESH备注还有效") }, "未过期照常注入：$on")
        // 翻转开关 → 过期便签恢复注入
        store.setSwitch("memoExpireFilter", false)
        val off = store.noteLines()
        assertTrue(off.any { it.contains("OLD备注已到期") }, "开关关掉后过期便签恢复注入：$off")
        tmp.deleteRecursively()
    }
}
