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
        assertEquals(listOf("note_organize", "simple_calc", "web_lookup", "write_article"), ids())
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
        // vc66（1220 真机）：裸「多少钱」不再触发算账技能（无主语追问被拉去调 calc）
        assertNull(Skills.match("多少钱"))
    }

    @Test
    fun webLookupMatchesLookupWords() {
        assertEquals("web_lookup", Skills.match("帮我查一下明天的天气")?.id)
        assertEquals("web_lookup", Skills.match("现在几点了")?.id)
        assertEquals("web_lookup", Skills.match("搜一下最新的新闻")?.id)
    }

    /** W4：时效词（利率/汇率/财报/股价/比分/发布）进 web_lookup triggers。 */
    @Test
    fun webLookupMatchesTimelyWords() {
        for (q in listOf("美联储最新利率是多少", "美元汇率现在多少", "茅台最新财报", "宁德时代股价", "昨晚的比分", "iPhone 新品发布会")) {
            assertEquals("web_lookup", Skills.match(q)?.id, "应命中 web_lookup: $q")
        }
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

    /** vc60：「介绍」触发词把「把X介绍那篇读一下」拉进写文章技能 → 4B 重写另存了重复产物。 */
    @Test
    fun readIntentDoesNotTriggerWriteArticle() {
        assertNull(Skills.match("把PocketOrca-LLM 介绍那篇读一下"))
        assertNull(Skills.match("把《杭州西湖》那篇打开念给我听"))
        assertNull(Skills.matchAll("帮我读一下之前写的那篇文章").firstOrNull { it.id == "write_article" })
        // 正常写作请求不受影响（read 线索会误杀的才要小心）
        assertEquals("write_article", Skills.match("帮我写一篇介绍杭州的短文")?.id)
        assertEquals("write_article", Skills.match("介绍一下杭州")?.id)
        // vc62：翻译不再命中 write_article（真机被自动落盘成垃圾产物）
        assertNull(Skills.match("把这段话翻译成英文"))
    }

    /** vc60：simple_calc 输出格式里的「已记到便签」措辞让 4B 每次算完都谎称记了便签。 */
    @Test
    fun simpleCalcDoesNotTellModelToClaimNote() {
        val body = Skills.all.first { it.id == "simple_calc" }.body
        assertTrue(!body.contains("补一句「已记到便签」"), body)
        assertTrue(body.contains("不要提便签"), body)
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
        assertTrue(withWeb.contains("web_search") && withWeb.contains("web_research") && withWeb.contains("open_url"),
            "有工具时保留完整研究流程步骤")
        // W4：联网步骤含 web_research/open_url，无工具时必须一并剥掉
        assertTrue(!without.contains("web_search"), "无工具时必须剥掉 web_search 步骤")
        assertTrue(!without.contains("web_research"), "无工具时必须剥掉 web_research 步骤")
        assertTrue(!without.contains("open_url"), "无工具时必须剥掉 open_url 步骤")
        assertTrue(without.contains("如实告诉用户你查不到"), "无工具时给如实兜底话术")
        assertTrue(without.startsWith(Skills.INJECT_PREFIX))
    }

    /** W4：研究流程合同——步骤、允许工具、输出格式、轮数预算（≤5 轮）逐条钉住。 */
    @Test
    fun webLookupResearchFlowContract() {
        val web = Skills.all.first { it.id == "web_lookup" }
        assertTrue(web.body.contains("## 允许工具") && web.body.contains("now、web_research、open_url、web_search"),
            "允许工具四件套")
        // 轮数预算：web_research 1 次 + open_url ≤2 + web_search ≤2 = ≤5，不与 16 轮熔断冲突
        assertTrue(web.body.contains("web_research（一次）"), "web_research 限 1 次")
        assertEquals(1, Regex("open_url 深挖（最多 2 次）").findAll(web.body).count(), "open_url ≤2")
        assertEquals(1, Regex("web_search（最多 2 次").findAll(web.body).count(), "web_search ≤2")
        assertTrue(web.body.contains("不超过 5 轮"), "总预算 ≤5 轮写进技能正文")
        // 输出格式：结论 + 3-5 要点 + 多链接来源 + 时效带日期
        assertTrue(web.body.contains("要点 3-5 条"))
        assertTrue(web.body.contains("逐条附上") && web.body.contains("标注页内日期"))
        // 数字类以交叉验证结论为准，分歧必须明示
        assertTrue(web.body.contains("交叉验证") && web.body.contains("来源不一致"))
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
