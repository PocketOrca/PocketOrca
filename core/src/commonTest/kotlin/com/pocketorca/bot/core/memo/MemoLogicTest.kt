package com.pocketorca.bot.core.memo

import com.pocketorca.bot.core.json.JArr
import com.pocketorca.bot.core.json.JObj
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** MemoLogic 行为单测（断言随迁自旧 LlamaLogicTest testVc227，vc227A–AO）。 */
class MemoLogicTest {

    private val lines = listOf(
        "- [事实] 05-12 我的笔记本是 MacBook Pro (src:chat)",
        "- [偏好] 05-12 我不喜欢喝咖啡 (src:chat)",
        "- [事实] 05-12 我对花生过敏 (src:chat)",
        "- [事实] 05-12 我住在杭州西湖区 (src:chat)",
        "- [事实] 05-12 我用的是 iPhone 15 (src:chat)",
        "- [计划] 05-12 下周三去医院复查 (src:chat)",
    )

    @Test
    fun tokenEstimationAndClip() {
        val c100 = "字".repeat(100)
        assertEquals(70, MemoLogic.estTokens(c100), "vc227A: 中文 100 字 = 70 tok")
        assertEquals(2, MemoLogic.estTokens("abcdefg"), "vc227B: ASCII 7 字符 = 2 tok")
        val cut = MemoLogic.clipTokens(c100, 35)
        assertTrue(MemoLogic.estTokens(cut) <= 35, "vc227C: clipTokens 不超预算")
        assertTrue(cut.length in 45..52, "vc227D: 截断按 token 反解字符（≈50 字）")
        assertEquals(0, MemoLogic.estTokens(null))
        assertEquals("", MemoLogic.clipTokens(null, 5))
        assertEquals("", MemoLogic.clipTokens("abc", 0))
    }

    @Test
    fun bigramsDoNotCrossPunctuation() {
        val bg = MemoLogic.bigrams("他说，你好")
        assertTrue("他说" in bg, "vc227E")
        assertTrue("你好" in bg, "vc227F")
        assertFalse("说，" in bg || "，你" in bg, "vc227G: 不跨标点组二元组")
    }

    @Test
    fun rankHitsOrderingAndLimits() {
        assertTrue(MemoLogic.rankHits("我的笔记本是什么", lines, 5).first().contains("MacBook"))
        assertTrue(MemoLogic.rankHits("咖啡", lines, 5).first().contains("咖啡"))
        assertTrue(MemoLogic.rankHits("花生过敏", lines, 5).first().contains("花生"))
        assertEquals(0, MemoLogic.rankHits("明天天气如何", lines, 5).size, "vc227K: 零命中不返回任何行")
        assertTrue(MemoLogic.rankHits("我", lines, 5).size <= 5, "vc227L")
        assertTrue(MemoLogic.rankHits("我住在杭州", lines, 2).size <= 2)
        assertEquals(0, MemoLogic.rankHits(null, lines, 5).size)
    }

    @Test
    fun formatEntryIsSingleLineAndBounded() {
        val ent = MemoLogic.formatEntry("事实", "05-12", "字".repeat(100), "chat")
        assertTrue(ent.startsWith("- [事实] 05-12 "), "vc227M")
        assertTrue(ent.endsWith("(src:chat)"), "vc227N")
        assertTrue(MemoLogic.bodyOf(ent).length <= MemoLogic.MAX_ENTRY_CHARS, "vc227O")
        assertFalse(ent.contains('\n'), "vc227P: 条目单行")
    }

    @Test
    fun buildBudgetAndSkipSemantics() {
        val h1 = MemoLogic.rankHits("我的笔记本是什么", lines, 5)
        assertTrue(MemoLogic.estTokens(MemoLogic.build("你是助手。", "我在杭州做嵌入式。", h1, 3).text) <= 800, "vc227Q")
        val b0 = MemoLogic.build("你是助手。", "我在杭州做嵌入式。", null, 3)
        assertFalse(b0.text.contains("[相关记忆]"), "vc227R: 无命中不写空节")
        assertTrue(b0.text.contains("<memo v=3>"), "vc227S: 块带版本号")
        val big = MemoLogic.build("大".repeat(3000), "用户", h1, 1)
        assertTrue(big.tokens <= 800, "vc227T")
        assertTrue(big.truncated, "vc227V")
        assertTrue(big.skipped, "vc227U: soul 不可截 → 跳过注入并报错")
        assertEquals(0, big.text.length, "vc227W")
    }

    @Test
    fun buildOrdersSectionsAndTruncatesUser() {
        val b = MemoLogic.build(
            "设定", "我在杭州做嵌入式。", listOf("- [确] 常驻事实"), listOf("- [确] 命中一"),
            2, "[今天] 2026-12-12",
        )
        assertTrue(b.text.startsWith("<memo v=2>\n[今天] 2026-12-12\n[设定]\n"), b.text)
        assertTrue(b.text.indexOf("[用户]") < b.text.indexOf("[常驻]"))
        assertTrue(b.text.indexOf("[常驻]") < b.text.indexOf("[相关记忆]"))
        assertTrue(b.text.endsWith("\n</memo>"))

        // user 过大：先截 user（soul 不可截），命中/常驻预算被挤压时如实标记 truncated
        val bigUser = MemoLogic.build("设定", "用户".repeat(700), listOf("- [确] 常驻事实"), listOf("- [确] 命中一"), 2, null)
        assertTrue(bigUser.truncated)
        assertTrue(bigUser.tokens <= 800)
    }

    @Test
    fun applyBlockIsIdempotentAndInsertsSystem() {
        val h1 = MemoLogic.rankHits("我的笔记本是什么", lines, 5)
        val blk = MemoLogic.build("你是助手。", "", h1, 5).text
        val msgs = JArr().put(JObj().put("role", "user").put("content", "我的笔记本是什么"))
        MemoLogic.applyBlock(msgs, blk)
        MemoLogic.applyBlock(msgs, blk)
        var blocks = 0
        for (i in 0 until msgs.length()) {
            if (msgs.optJSONObject(i)!!.optString("content").contains("<memo v=")) blocks++
        }
        assertEquals(1, blocks, "vc227X: 两轮注入只有一个块（幂等）")
        assertEquals("system", msgs.optJSONObject(0)!!.optString("role"), "vc227Y")
        assertEquals(2, msgs.length(), "vc227Z: 原有 user 未丢")
        MemoLogic.removeBlock(msgs)
        assertEquals(1, msgs.length(), "vc227AA")
        assertEquals("user", msgs.optJSONObject(0)!!.optString("role"), "vc227AB")
    }

    @Test
    fun applyBlockAppendsToExistingSystem() {
        val blk = MemoLogic.build("你是助手。", "", lines.subList(0, 1), 5).text
        val msgs = JArr().put(JObj().put("role", "system").put("content", "用户自己的系统提示词"))
        MemoLogic.applyBlock(msgs, blk)
        assertEquals(1, msgs.length(), "vc227AC")
        assertTrue(msgs.optJSONObject(0)!!.optString("content").startsWith("用户自己的系统提示词"), "vc227AD")
        MemoLogic.removeBlock(msgs)
        assertEquals("用户自己的系统提示词", msgs.optJSONObject(0)!!.optString("content"), "vc227AE")
    }

    @Test
    fun ruleExtractionTenSentences() {
        val cases = listOf(
            "记住我下周三要去医院复查" to "去医院复查",
            "以后回答简短一点" to "回答简短一点",
            "我习惯晚上十点后不看手机" to "晚上十点后不看手机",
            "别忘了我对花生过敏" to "我对花生过敏",
            "我的生日是5月3日" to "生日是5月3日",
            "我叫张伟" to "我叫张伟",
            "我住在杭州" to "我住在杭州",
            "提醒我明天交房租" to "明天交房租",
            "今天天气怎么样" to null,
            "帮我写个python函数" to null,
        )
        val ok = cases.count { (text, want) ->
            val r = MemoLogic.extractRule(text)
            if (want == null) r == null else r != null && r.text.contains(want)
        }
        assertTrue(ok >= 9, "vc227AF: 10 条「记住 X」抽取正确 ≥9（实测 $ok/10）")
        assertEquals("偏好", MemoLogic.extractRule("以后回答简短一点")!!.category, "vc227AG")
        assertEquals("事实", MemoLogic.extractRule("我的生日是5月3日")!!.category, "vc227AH")
        assertEquals("计划", MemoLogic.extractRule("提醒我明天交房租")!!.category)
        assertNull(MemoLogic.extractRule(""))
        assertNull(MemoLogic.extractRule(null))
    }

    @Test
    fun mergeAndEditEntries() {
        val md1 = "- [事实] 05-12 我用的是 iPhone 15 (src:chat)\n"
        val md2 = MemoLogic.appendOrMerge(md1, "- [事实] 05-13 我用的是 iPhone 15 Pro (src:chat)")
        assertEquals(1, MemoLogic.entryLines(md2).size, "vc227AI: 相似条目合并")
        assertTrue(md2.contains("iPhone 15 Pro"), "vc227AJ: 合并后取新值")
        val md3 = MemoLogic.appendOrMerge(md1, "- [事实] 05-13 我不喝咖啡 (src:chat)")
        assertEquals(2, MemoLogic.entryLines(md3).size, "vc227AK: 不同条目追加")
        assertTrue(MemoLogic.entryAt(md3, 0)!!.contains("iPhone"), "vc227AL")
        val md4 = MemoLogic.replaceEntry(md3, 1, "- [偏好] 05-13 我不喝咖啡 (src:user)")
        assertTrue(MemoLogic.entryAt(md4, 1)!!.contains("偏好"), "vc227AM")
        val md5 = MemoLogic.removeEntry(md4, 0)
        assertEquals(1, MemoLogic.entryLines(md5).size, "vc227AN")
        assertTrue(MemoLogic.entryAt(md5, 0)!!.contains("咖啡"), "vc227AO")
        assertNull(MemoLogic.removeEntry(md4, 9))
        assertNull(MemoLogic.entryAt(md4, 9))
    }

    @Test
    fun spliceBlockKeepsSurroundingText() {
        assertEquals("前文\n\n<memo v=3>\n新\n</memo>", MemoLogic.spliceBlock("前文\n\n<memo v=2>\n旧\n</memo>", "<memo v=3>\n新\n</memo>"))
        assertEquals("前文\n\n后文", MemoLogic.spliceBlock("前文\n\n<memo v=2>\n旧\n</memo>\n\n后文", ""))
        assertEquals("前文\n\n<memo v=3>\n新\n</memo>", MemoLogic.spliceBlock("前文", "<memo v=3>\n新\n</memo>"))
        assertEquals("", MemoLogic.spliceBlock("", ""))
    }

    @Test
    fun javaTrimAndSplitSemanticsArePreserved() {
        // 全角空格不能被当空白裁掉：旧库 key 依赖这条
        assertEquals("　设定　", MemoLogic.norm("　设定　"))
        assertEquals("a b", MemoLogic.norm("  a \n b  "))
        assertEquals(0, MemoLogic.entryLines("\n\n").size)
        assertEquals(1, MemoLogic.entryLines("- [事实] a").size)
        assertEquals(2, MemoLogic.entryLines("- [事实] a\n- [偏好] b\n").size)
    }
}
