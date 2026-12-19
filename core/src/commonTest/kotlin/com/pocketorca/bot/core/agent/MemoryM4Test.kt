package com.pocketorca.bot.core.agent

import com.pocketorca.bot.core.skills.Skills
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MEMORY-v2-1215 M4：write_article 技能合同 + 「已保存」谎报审计。
 */
class MemoryM4Test {

    @Test
    fun writeArticleSkillTriggersAndCarriesContract() {
        for (q in listOf("帮我写一篇文章介绍杭州", "写一篇关于秋天的短文", "介绍一下杭州")) {
            val s = Skills.match(q)
            assertNotNull(s, "应命中技能: $q")
            assertEquals("write_article", s.id, "应命中 write_article: $q")
        }
        // vc62：翻译是聊天任务，不再命中 write_article（真机 4B 回「I don't have access to save artifacts…」并落盘垃圾产物）
        assertNull(Skills.match("请把这句话翻译成英文：我每天早上六点去公园跑步。"))
        assertNull(Skills.match("把这段话翻译成英文"))
        val s = Skills.all.first { it.id == "write_article" }
        val b = Skills.block(s)
        // 四段齐全
        for (sec in listOf("触发条件", "步骤", "允许工具", "输出格式")) assertTrue(s.body.contains(sec), "缺段落：$sec")
        // 合同要点：检索 ≤5 轮 → save_artifact → 回执带 artifact 指针
        assertTrue(s.body.contains("不超过 5 轮"), "检索轮数上限")
        assertTrue(s.body.contains("save_artifact") && s.body.contains("kind=article"), "必须调 save_artifact")
        assertTrue(s.body.contains("artifact:<id>"), "回执必须带产物指针")
        assertTrue(s.body.contains("未真正保存前") || s.body.contains("没真正成功之前"), "禁止未保存先宣称")
        // 改稿：read_artifact → 重新 save_artifact（新 id，旧件不覆盖）
        assertTrue(s.body.contains("read_artifact") && s.body.contains("新 id，旧件不覆盖"), "改稿流程合同")
        // 注入块前缀对 MemoLogic 可见
        assertTrue(b.startsWith(Skills.INJECT_PREFIX))
        assertTrue(b.contains("artifact 指针"), "块尾叮嘱也要提指针: $b")
    }

    @Test
    fun claimSavedWithoutSaveArtifactIsLie() {
        val lie = AssertionAudit.audit("已保存：杭州游记（artifact:1 #abcd1234）", emptySet(), "帮我写一篇文章介绍杭州")
        assertNotNull(lie, "宣称已保存却没有 save_artifact → 谎报")
        assertEquals("已保存", lie.claim)
        assertEquals(setOf("save_artifact"), lie.expectedTools)
        assertNull(lie.catchUpTool, "正文要模型重出，不自动补写")
        // 「已写好」同样受审
        val lie2 = AssertionAudit.audit("文章已写好，请查收", emptySet(), "写一篇短文")
        assertNotNull(lie2)
        assertEquals("save_artifact", lie2.expectedTools.single())
        // 真调过 save_artifact → 不判
        assertNull(AssertionAudit.audit("已保存：杭州游记（artifact:1 #abcd1234）", setOf("save_artifact"), "写一篇…"))
        // 历史引用不判
        assertNull(AssertionAudit.audit("你之前已保存过《杭州游记》", emptySet(), "写一篇…"))
        // 便签口径不受影响
        assertNull(AssertionAudit.audit("已记到便签：买牛奶", setOf("note"), "记到便签：买牛奶"))
        assertNotNull(AssertionAudit.audit("已记到便签：买牛奶", emptySet(), "记到便签：买牛奶"))
    }
}
