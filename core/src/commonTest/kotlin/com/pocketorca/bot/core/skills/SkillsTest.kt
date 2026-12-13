package com.pocketorca.bot.core.skills

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 模块 D 技能层：触发词命中（纯函数）与注入块口径。 */
class SkillsTest {

    private fun ids() = Skills.all.map { it.id }

    @Test
    fun threeBuiltinSkillsArePresent() {
        assertEquals(listOf("note_organize", "simple_calc", "web_lookup"), ids())
        // 每个 SKILL.md 必须含 BRIEF 要求的四段
        for (s in Skills.all) {
            for (sec in listOf("触发条件", "步骤", "允许工具", "输出格式")) {
                assertTrue(s.body.contains(sec), "技能 ${s.id} 缺段落：$sec")
            }
        }
    }

    @Test
    fun noteOrganizeMatchesNoteWords() {
        assertEquals("note_organize", Skills.match("帮我把待办列一下")?.id)
        assertEquals("note_organize", Skills.match("记到便签里")?.id)
        assertEquals("note_organize", Skills.match("整理笔记")?.id)
    }

    @Test
    fun writeIntentPhrasesDoNotTriggerNoteSkill() {
        // 「记一下/帮我记」归 WriteIntent 确定性写事实层（vc21），技能层不得抢，否则双写
        assertNull(Skills.match("帮我记住：我的车是黑色途观"))
        assertNull(Skills.match("记一下：明天开会"))
    }

    @Test
    fun simpleCalcMatchesCalcWords() {
        assertEquals("simple_calc", Skills.match("算一下 23.5*4")?.id)
        assertEquals("simple_calc", Skills.match("总共花了多少钱")?.id)
        assertEquals("simple_calc", Skills.match("记账 午饭 18 块")?.id)
    }

    @Test
    fun webLookupMatchesLookupWords() {
        assertEquals("web_lookup", Skills.match("帮我查一下明天的天气")?.id)
        assertEquals("web_lookup", Skills.match("现在几点了")?.id)
        assertEquals("web_lookup", Skills.match("搜一下最新的新闻")?.id)
    }

    @Test
    fun noMatchReturnsNull() {
        assertNull(Skills.match("你好"))
        assertNull(Skills.match(""))
        assertNull(Skills.match("   "))
    }

    @Test
    fun moreHitsWinsDeterministically() {
        // 「算一下多少钱」两词都属 simple_calc（≥2 命中），不应被 web_lookup 的「多少钱一」抢走
        assertEquals("simple_calc", Skills.match("算一下这单多少钱")?.id)
        // 同分时按内置顺序（deterministic）
        val s = Skills.match("查一下多少钱一公斤")!!
        assertTrue(s.id == "simple_calc" || s.id == "web_lookup")
    }

    @Test
    fun blockCarriesGuardedPrefixAndInstruction() {
        val b = Skills.block(Skills.all.first())
        assertTrue(b.startsWith(Skills.INJECT_PREFIX), "注入块必须以【系统注入·技能】开头（MemoLogic 据此跳过）")
        assertTrue(b.startsWith("【系统注入·"), "前缀须落在 MemoLogic.INJECT_HEAD 口径内")
        assertTrue(b.contains("完成后用一句话告诉用户结果"))
        assertTrue(b.contains(Skills.all.first().id))
    }
}

/** P1-6：多技能合并 + 无 web_search 时剥步骤（AUDIT-1213 缺陷⑥）。 */
class SkillsMatchAllTest {

    @Test
    fun calcAndNoteBothMatch() {
        val ids = Skills.matchAll("算一下 23*4，记到便签").map { it.id }
        assertTrue(ids.contains("simple_calc"), "应命中 simple_calc: $ids")
        assertTrue(ids.contains("note_organize"), "应命中 note_organize: $ids")
        assertTrue(ids.size <= 2, "最多注入 2 个")
    }

    @Test
    fun orderByHitCount() {
        val ids = Skills.matchAll("算一下多少钱，总共花了多少").map { it.id }
        assertEquals("simple_calc", ids.first())
    }

    @Test
    fun singleSkillTextStillOne() {
        assertEquals(listOf("web_lookup"), Skills.matchAll("今天几号").map { it.id })
        assertTrue(Skills.matchAll("你好").isEmpty())
    }

    @Test
    fun webLookupStrippedWhenNoWebSearch() {
        val web = Skills.all.first { it.id == "web_lookup" }
        val withWeb = Skills.block(web, hasWebSearch = true)
        val without = Skills.block(web, hasWebSearch = false)
        assertTrue(withWeb.contains("web_search"), "有工具时保留联网步骤")
        assertTrue(!without.contains("web_search"), "无工具时必须剥掉 web_search 步骤")
        assertTrue(without.contains("如实告诉用户你查不到"), "无工具时给如实兜底话术")
        assertTrue(without.startsWith(Skills.INJECT_PREFIX))
    }

    /** vc246：联网技能不许只给一句——要点列表要留得住，尾部叮嘱不能压回「一句话」。 */
    @Test
    fun webLookupAsksForBulletsNotOneSentence() {
        val web = Skills.all.first { it.id == "web_lookup" }
        val b = Skills.block(web, hasWebSearch = true)
        assertTrue(b.contains("3-5 条"), "新闻/对比类必须要求多条要点: $b")
        assertTrue(!b.contains("完成后用一句话告诉用户结果"), "联网技能不能再被一句话叮嘱压扁")
        // 其它技能保持原口径
        val note = Skills.all.first { it.id == "note_organize" }
        assertTrue(Skills.block(note).contains("完成后用一句话告诉用户结果"))
    }
}
